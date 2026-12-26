import { readFileSync } from 'node:fs';
import { runInThisContext } from 'node:vm';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

const script = readFileSync('staff-app/src/firstPaint.js', 'utf8');
/** As the browser runs it in the head: a script of its own, and not a module. */
const start = () => {
  delete document.documentElement.dataset.mode;
  runInThisContext(script);
  return document.documentElement.getAttribute('data-mode');
};

describe('the start of a page', () => {
  beforeEach(() => {
    localStorage.clear();
  });
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it.each(['light', 'dark'])('is %s when that was used last', (mode) => {
    localStorage.setItem('mode', mode);
    expect(start()).toBe(mode);
  });

  it.each(['system', '', 'DARK', 'purple', '{"mode":"dark"}', '"><script>', '__proto__'])(
    'follows the computer when "%s" is kept',
    (kept) => {
      localStorage.setItem('mode', kept);
      expect(start()).toBeNull();
    },
  );

  it('follows the computer when nothing is kept, or nothing can be', () => {
    expect(start()).toBeNull();
    vi.spyOn(Storage.prototype, 'getItem').mockImplementation(() => {
      throw new DOMException('blocked', 'SecurityError');
    });
    expect(start()).toBeNull();
  });

  /** Story 8.1. */
  describe('in colour', () => {
    const startAt = (address: string) => {
      window.history.replaceState(null, '', address);
      delete document.documentElement.dataset.palette;
      runInThisContext(script);
      return document.documentElement.getAttribute('data-palette');
    };
    const later = () => String(Date.now() + 60_000);
    /** As shared/lastPalette.ts keeps it. */
    const keep = (value: string) => {
      document.cookie = `__Host-palette=${value}; Path=/; Secure; SameSite=Strict`;
    };
    const forgetAll = () => {
      document.cookie = '__Host-palette=; Path=/; Secure; SameSite=Strict; Max-Age=0';
      document.cookie = 'other=; Path=/; Max-Age=0';
    };
    beforeEach(forgetAll);
    afterEach(() => {
      forgetAll();
      startAt('/');
    });

    it('has the palette of the person until the session ends', () => {
      keep(`sea.${later()}`);
      expect(startAt('/')).toBe('sea');
      expect(startAt('/appearance')).toBe('sea');
      keep(`sea.${String(Date.now() - 1)}`);
      expect(startAt('/')).toBeNull();
    });

    it('finds it beside other cookies, and takes no other one for it', () => {
      document.cookie = `other=__Host-palette=mango.${later()}; Path=/`;
      expect(startAt('/')).toBeNull();
      keep(`sea.${later()}`);
      expect(startAt('/')).toBe('sea');
    });

    it.each(['', 'sea', 'sea.soon', '.9999999999999', '"sea.9999999999999"'])(
      'is Lavender when "%s" is kept',
      (kept) => {
        keep(kept);
        expect(startAt('/')).toBeNull();
      },
    );

    // From the text of App.tsx, so that a new page for somebody who isn't signed in can't be
    // forgotten here. Every page with <Start> asks who is signed in.
    const routes = [
      ...readFileSync('staff-app/src/App.tsx', 'utf8').matchAll(
        /<Route path="([^"]+)" element=\{<(\w+)/g,
      ),
    ].map(([, path = '', element = '']) => ({ path: path.replace(/:\w+/g, '1'), element }));
    const free = routes.filter(({ element }) => !['Start', 'Navigate'].includes(element));
    const known = routes.filter(({ element }) => element === 'Start');

    it('knows every page that needs no sign-in', () => {
      expect(free.map(({ path }) => path)).toEqual(['/set-up', '/join', '/reset']);
      expect(known.length).toBeGreaterThan(5);
      expect(routes).toHaveLength(free.length + known.length + 1);
    });

    it.each(free)('is Lavender at $path, however it is written', ({ path }) => {
      keep(`sea.${later()}`);
      const capitals = path.toUpperCase();
      for (const address of [path, `${path}/`, `${path}/more`, capitals, `${capitals}/`]) {
        expect(startAt(address), address).toBeNull();
      }
    });

    it.each(known)('has the palette at $path', ({ path }) => {
      keep(`sea.${later()}`);
      expect(startAt(path)).toBe('sea');
    });

    it('has the palette at an address that only begins like one of them', () => {
      keep(`sea.${later()}`);
      expect(startAt('/joined')).toBe('sea');
    });
  });
});
