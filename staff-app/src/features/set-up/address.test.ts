import { expect, it } from 'vitest';
import { authenticatorAddress } from './address';

it('holds the product, the person and the key', () => {
  const address = authenticatorAddress('Files Across', 'robin+a&b@clinic.example', 'ABCD2345');

  expect(address).toBe(
    'otpauth://totp/Files%20Across:robin%2Ba%26b%40clinic.example?secret=ABCD2345&issuer=Files%20Across',
  );
});
