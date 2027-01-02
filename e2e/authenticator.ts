import { createHmac } from 'node:crypto';

const LETTERS = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
const STEP = 30_000;

/** The code of an authenticator app (RFC 6238), now or some steps of 30 seconds ago. */
export function codeOf(key: string, stepsAgo = 0): string {
  const bits = Array.from(key, (one) => LETTERS.indexOf(one).toString(2).padStart(5, '0')).join('');
  const secret = Buffer.from((bits.match(/.{8}/g) ?? []).map((byte) => Number.parseInt(byte, 2)));
  const step = Buffer.alloc(8);
  step.writeBigUInt64BE(BigInt(Math.floor(Date.now() / STEP) - stepsAgo));
  const hash = createHmac('sha1', secret).update(step).digest();
  const number = hash.readUInt32BE((hash.at(-1) ?? 0) & 15) & 0x7fffffff;
  return String(number % 1_000_000).padStart(6, '0');
}

/** Waits when the current code would end while it is being typed. */
export async function untilCodeLasts(): Promise<void> {
  const left = STEP - (Date.now() % STEP);
  if (left < 8000) {
    await new Promise((resolve) => setTimeout(resolve, left + 100));
  }
}
