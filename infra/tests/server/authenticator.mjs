/** The code of an authenticator app, for check-release.sh: node authenticator.mjs <key> [steps ago] */
import { createHmac } from 'node:crypto';

const [, , key = '', ago = '0'] = process.argv;
const letters = 'ABCDEFGHIJKLMNOPQRSTUVWXYZ234567';
const bits = Array.from(key, (one) => letters.indexOf(one).toString(2).padStart(5, '0')).join('');
const secret = Buffer.from((bits.match(/.{8}/g) ?? []).map((byte) => parseInt(byte, 2)));
const step = Buffer.alloc(8);
step.writeBigUInt64BE(BigInt(Math.floor(Date.now() / 30_000) - Number(ago)));
const hash = createHmac('sha1', secret).update(step).digest();
const number = hash.readUInt32BE((hash.at(-1) ?? 0) & 15) & 0x7fffffff;
console.log(String(number % 1_000_000).padStart(6, '0'));
