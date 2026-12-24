import { cleanup, render, screen } from '@testing-library/react';
import { afterEach, expect, it } from 'vitest';
import { QrCode } from './QrCode';

afterEach(cleanup);

it('draws the whole code, with its empty border', () => {
  const words = 'Invented';
  render(<QrCode text="A" label={words} />);
  const image = screen.getByRole('img', { name: words });
  const path = image.querySelector('path')?.getAttribute('d') ?? '';

  // The smallest code has 21 squares on each side. The standard asks for a border of 4.
  expect(image.getAttribute('viewBox')).toBe('0 0 29 29');
  // Its corner marks begin right behind the border.
  expect(path).toMatch(/^M4 4h1v1h-1zM5 4h/);
  expect(path).toContain('M24 4h');
  expect(path).toContain('M4 24h');
});
