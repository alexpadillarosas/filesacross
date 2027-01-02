import { expect, it } from 'vitest';
import { groupPhone, phoneDigits } from './phone';

it.each([
  ['0255501234', '(02) 5550 1234'],
  ['0491570006', '0491 570 006'],
  ['1300975707', '1300 975 707'],
  ['1800160401', '1800 160 401'],
  ['139999', '13 99 99'],
  ['', ''],
])('writes %s in groups', (digits, grouped) => {
  expect(groupPhone(digits)).toBe(grouped);
});

it.each([
  ['(02) 5550 1234', '0255501234'],
  ['+61 2 5550\u20111234', '0255501234'],
  ['+61 (0)2 5550 1234', '0255501234'],
  ['0011 61 1300 975 707', '1300975707'],
  ['\uff10\uff12 5550\u200b1234', '0255501234'],
  ['reception', 'reception'],
])('reads %s', (typed, digits) => {
  expect(phoneDigits(typed)).toBe(digits);
});
