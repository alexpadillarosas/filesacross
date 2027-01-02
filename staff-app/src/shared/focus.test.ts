import { afterEach, describe, expect, it } from 'vitest';
import { forgetFocus, heading } from './focus';

afterEach(() => {
  document.body.innerHTML = '';
});

describe('the heading where somebody goes on', () => {
  it('is the one of the panel that they were in, until that is forgotten', () => {
    document.body.innerHTML =
      '<h1>Page</h1><section data-panel><h2>Panel</h2><button>In it</button></section>';
    const panel = document.querySelector<HTMLElement>('section') ?? document.body;
    document.querySelector('button')?.focus();
    expect(heading()?.textContent).toBe('Panel');
    // That of another one changes nothing.
    forgetFocus(document.createElement('section'));
    expect(heading()?.textContent).toBe('Panel');
    forgetFocus(panel);
    expect(heading()?.textContent).toBe('Page');
    document.querySelector('button')?.blur();
    document.querySelector('button')?.focus();
    forgetFocus();
    expect(heading()?.textContent).toBe('Page');
  });
});
