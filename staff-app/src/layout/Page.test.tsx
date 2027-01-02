import { createRoot } from 'react-dom/client';
import { afterEach, beforeEach, expect, it, vi } from 'vitest';
import '../i18n';
import { Field } from '../shared/Field';
import { TextButton } from '../shared/TextButton';
import { Page } from './Page';

const EMPTY = { value: '', onChange: vi.fn(), autoComplete: 'off' } as const;

// As in a browser. Otherwise React does everything that is left before the test can look.
beforeEach(() => {
  vi.stubGlobal('IS_REACT_ACT_ENVIRONMENT', false);
});
afterEach(() => {
  vi.unstubAllGlobals();
  document.body.replaceChildren();
});

/** What has the focus at the moment when the text appears. */
function focusWhenShown(text: string): Promise<Element | null> {
  return new Promise((resolve) => {
    new MutationObserver((_, observer) => {
      if (document.body.textContent.includes(text)) {
        observer.disconnect();
        resolve(document.activeElement);
      }
    }).observe(document.body, { childList: true, characterData: true, subtree: true });
  });
}

// Whoever presses Tab at once would otherwise lose the place again.
it('moves to the heading in the moment when a page appears', async () => {
  const root = createRoot(document.body.appendChild(document.createElement('div')));
  for (const title of ['Invented first', 'Invented second']) {
    const focus = focusWhenShown(title);
    root.render(<Page key={title} title={title} />);
    expect((await focus)?.textContent).toBe(title);
  }
  root.unmount();
});

it('moves to a wrong field in the moment when the problem appears', async () => {
  const root = createRoot(document.body.appendChild(document.createElement('div')));
  const label = 'Invented';
  const field = (problem?: string) => <Field label={label} problem={problem} {...EMPTY} />;
  const shown = focusWhenShown(label);
  root.render(field());
  await shown;
  const focus = focusWhenShown('This is wrong');
  root.render(field('This is wrong'));
  expect((await focus)?.tagName).toBe('INPUT');
  root.unmount();
});

it.each([
  ['INPUT', (label: string) => <Field startsWithFocus label={label} {...EMPTY} />],
  ['BUTTON', (label: string) => <TextButton startsWithFocus label={label} onClick={vi.fn()} />],
])('starts with the focus when it takes the place of something else: %s', async (tag, make) => {
  const root = createRoot(document.body.appendChild(document.createElement('div')));
  const focus = focusWhenShown('Invented');
  root.render(make('Invented'));
  expect((await focus)?.tagName).toBe(tag);
  root.unmount();
});
