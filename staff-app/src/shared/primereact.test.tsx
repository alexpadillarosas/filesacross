import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { PrimeReactProvider } from 'primereact/api';
import { Button } from 'primereact/button';
import { afterEach, expect, it, vi } from 'vitest';

afterEach(cleanup);

/** No screen uses PrimeReact yet. This shows that version 10 works with our version of React. */
it('PrimeReact works with this version of React', () => {
  const words = 'Invented';
  const pressed = vi.fn();
  render(
    <PrimeReactProvider value={{ unstyled: true }}>
      <Button label={words} onClick={pressed} />
    </PrimeReactProvider>,
  );
  fireEvent.click(screen.getByRole('button', { name: words }));

  expect(pressed).toHaveBeenCalledOnce();
});
