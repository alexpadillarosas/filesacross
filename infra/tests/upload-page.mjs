/** Serves the page of the upload test from the stand-in, with the headers of infra/upload-test.yaml. */
import { once } from 'node:events';
import { createServer } from 'node:http';
import { sign } from '../upload-test/s3.mjs';
import { template } from './template.mjs';

/** All that the template lets CloudFront add. @returns {Record<string, string>} */
export function headers() {
  /**
   * @type {{ Resources: { Headers: { Properties: { ResponseHeadersPolicyConfig: {
   *   SecurityHeadersConfig: {
   *     ContentSecurityPolicy: { ContentSecurityPolicy: string }, ContentTypeOptions: object,
   *     FrameOptions: { FrameOption: string }, ReferrerPolicy: { ReferrerPolicy: string },
   *     StrictTransportSecurity: { AccessControlMaxAgeSec: number },
   *   },
   *   CustomHeadersConfig: { Items: { Header: string, Value: string }[] },
   * } } } } }}
   */
  const { Resources } = template('upload-test');
  const { SecurityHeadersConfig: security, CustomHeadersConfig: own } =
    Resources.Headers.Properties.ResponseHeadersPolicyConfig;
  /** @type {Record<string, string>} */
  const all = {
    'content-security-policy': security.ContentSecurityPolicy.ContentSecurityPolicy,
    'x-content-type-options': 'nosniff',
    'x-frame-options': security.FrameOptions.FrameOption,
    'referrer-policy': security.ReferrerPolicy.ReferrerPolicy,
    'strict-transport-security': `max-age=${security.StrictTransportSecurity.AccessControlMaxAgeSec}`,
  };
  if (Object.keys(security).length !== Object.keys(all).length) throw new Error('A new header');
  for (const { Header, Value } of own.Items) all[Header.toLowerCase()] = Value;
  return all;
}

/**
 * @param {import('../upload-test/s3.mjs').Store} pages
 * @param {string} origin of the stand-in, which the page may reach in place of S3
 */
export async function servePage(pages, origin) {
  const fixed = headers();
  const policy = fixed['content-security-policy'] ?? '';
  let refused = 0;
  const server = createServer((request, response) => {
    // Takes everything and never answers, like a connection that hangs.
    if (request.url === '/hangs') {
      request.resume();
      return;
    }
    // As a filter: it refuses, and names no other page that may read this.
    if (request.url === '/refused') {
      refused++;
      request.resume();
      response.writeHead(403).end('Blocked by the invented filter');
      return;
    }
    const name = new URL(request.url ?? '/', 'http://page').pathname.slice(1) || 'index.html';
    fetch(sign(pages, 'GET', name))
      .then(async (answer) => {
        const content = Buffer.from(await answer.arrayBuffer());
        response.writeHead(answer.status, {
          ...fixed,
          'content-type': answer.headers.get('content-type') ?? 'text/plain',
        });
        response.end(content);
      })
      .catch(() => {
        if (!response.headersSent) response.writeHead(502);
        response.end();
      });
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const address = server.address();
  if (address === null || typeof address === 'string') throw new Error('No port');
  // The same server under another name, which makes it another page for a browser.
  const filter = `http://localhost:${address.port}`;
  fixed['content-security-policy'] = policy.replace(
    'https://*.s3.ap-southeast-2.amazonaws.com',
    `${origin} ${filter}`,
  );
  return {
    refusing: `${filter}/refused`,
    /** How often that address was asked. */
    refused: () => refused,
    page: `http://127.0.0.1:${address.port}`,
    stop: () => {
      server.closeAllConnections();
      server.close();
    },
  };
}
