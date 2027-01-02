// Does WebKit stall on page loads that switch the browsing context group (Cross-Origin-Opener-Policy)?
import { createSecureServer } from 'node:http2';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { webkit } from '@playwright/test';
const HOPS = Number(process.argv[2] ?? 150), EACH = Number(process.argv[3] ?? 3), LIMIT = 12_000;
const dir = mkdtempSync(join(tmpdir(), 'coop-'));
execFileSync('openssl', ['req','-x509','-newkey','ec','-pkeyopt','ec_paramgen_curve:prime256v1','-nodes','-days','2','-subj','/CN=localhost','-keyout',join(dir,'k'),'-out',join(dir,'c')], { stdio: 'ignore' });
const answered = new Map();
const server = createSecureServer({ key: readFileSync(join(dir,'k')), cert: readFileSync(join(dir,'c')), allowHTTP1: true }, (q, a) => {
  const u = new URL(q.url, 'https://x');
  if (u.pathname === '/s.js') { a.writeHead(200, { 'content-type': 'text/javascript' }); a.end('document.title="ran"'); return; }
  answered.set(u.search, (answered.get(u.search) ?? 0) + 1);
  const h = { 'content-type': 'text/html' };
  if (u.pathname === '/coop') h['cross-origin-opener-policy'] = 'same-origin';
  a.writeHead(200, h); a.end('<!doctype html><title>x</title><script type=module src=/s.js></script><h1>Hello</h1>');
});
await new Promise((r) => server.listen(0, '127.0.0.1', r));
const base = `https://localhost:${server.address().port}`;
const total = {};
async function one(kind, way, n) {
  const key = `${kind} ${way}`; const t = (total[key] ??= { loads: 0, stalls: 0, answered: 0, oldUrl: 0, again: 0 });
  const browser = await webkit.launch();
  try {
    const context = await browser.newContext({ ignoreHTTPSErrors: true });
    let page = await context.newPage();
    for (let i = 0; i < HOPS; i++) {
      if (way === 'tab') { await page.close(); page = await context.newPage(); }
      else if (way === 'blank') await page.goto('about:blank');
      const before = page.url(); const q = `?${kind}-${way}-${n}-${i}`;
      t.loads++;
      try { await page.goto(`${base}/${kind}${q}`, { timeout: LIMIT }); }
      catch (e) {
        if (e.name !== 'TimeoutError') throw e;
        t.stalls++; if (answered.get(q)) t.answered++; if (page.url() === before) t.oldUrl++;
        try { await page.goto('about:blank', { timeout: LIMIT }); await page.goto(`${base}/${kind}${q}`, { timeout: LIMIT }); t.again++; } catch { await page.close(); page = await context.newPage(); }
      }
    }
  } finally { await browser.close(); }
}
const start = Date.now();
for (const way of ['blank', 'tab'])
  await Promise.all(['coop', 'plain'].flatMap((kind) => Array.from({ length: EACH }, (_, n) => one(kind, way, n))));
server.close(); console.log(process.platform, `${Math.round((Date.now() - start) / 1000)} s`); console.table(total);
