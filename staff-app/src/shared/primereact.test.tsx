import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { Button } from 'primereact/button';
import { afterEach, expect, it, vi } from 'vitest';
import { PRIMEREACT } from './primereact';

afterEach(cleanup);

/** PrimeReact 10 is older than our version of React. This shows that they work together. */
it('PrimeReact works with this version of React', () => {
  const words = 'Invented';
  const pressed = vi.fn();
  render(
    <PrimeReactProvider value={PRIMEREACT}>
      <Button label={words} onClick={pressed} />
    </PrimeReactProvider>,
  );
  fireEvent.click(screen.getByRole('button', { name: words }));

  expect(pressed).toHaveBeenCalledOnce();
  expect(document.querySelectorAll('style')).toHaveLength(0);
});
