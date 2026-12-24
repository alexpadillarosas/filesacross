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
});
