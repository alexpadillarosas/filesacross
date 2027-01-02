import { useLayoutEffect } from 'react';
import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import '../i18n';
import { panelHeading } from '../shared/focus';
import { Panel } from './Panel';

// As in a browser. Otherwise React does everything that is left before the test can look.
beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', false);
});
afterEach(() => {
  vi.unstubAllGlobals();
  document.body.replaceChildren();
});

const TITLE = 'Invented';

/** As the Map does it, for whoever opened it there. */
function OpenedFromTheMap({ onClose }: { onClose: () => void }) {
  useLayoutEffect(() => {
    panelHeading()?.focus();
  }, []);
  return (
    <Panel title={TITLE} isBeside beside="invented-map" onClose={onClose}>
      {null}
    </Panel>
  );
}

// In a browser, 8 ms after the focus were too early once, and the panel stayed open.
it('closes with Escape from the moment when its heading has the focus', async () => {
  const closed = vi.fn();
  const focused = new Promise<void>((resolve) => {
    document.addEventListener(
      'focusin',
      ({ target }) => {
        target?.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
        resolve();
      },
      { once: true },
    );
  });
  const root = createRoot(document.body.appendChild(document.createElement('div')));
  root.render(<OpenedFromTheMap onClose={closed} />);
  await focused;
  expect(document.activeElement?.textContent).toBe(TITLE);
  expect(closed).toHaveBeenCalledOnce();
  root.unmount();
});
