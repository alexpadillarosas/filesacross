import { describe, expect, it } from 'vitest';
import { differenceOf, warningsAbout } from './compare';

describe('two addresses', () => {
  it.each([
    ['records@harbour.example', 'desk@harbour.example', ['', 'desk', '@harbour.example']],
    ['records@harbour.example', 'records@harb0ur.example', ['records@harb', '0', 'ur.example']],
    ['aa@x.example', 'aaa@x.example', ['aa', 'a', '@x.example']],
    ['aaa@x.example', 'aa@x.example', ['aa', '', '@x.example']],
  ])('differ in one part: %s, %s', (before, after, parts) => {
    expect(differenceOf(before, after)).toEqual(parts);
  });

  it.each([
    ['records@harbour.example', 'desk@harbour.example', []],
    ['records@harbour.example', 'records@harb0ur.example', ['otherDomain']],
    ['records@harbour.example', 'harbour@gmail.com', ['otherDomain', 'freeMail']],
    ['old@gmail.com', 'new@gmail.com', ['freeMail']],
  ])('are looked at twice: %s, %s', (before, after, warnings) => {
    expect(warningsAbout(before, after)).toEqual(warnings);
  });
});
