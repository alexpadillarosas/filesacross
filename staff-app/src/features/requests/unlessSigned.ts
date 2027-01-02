/** What is wrong with an Old Practice of the form. */
type Wrong = 'entry-rejected' | 'entry-twice';

/**
 * Names the text for a refusal. Once a part of the form is signed, nobody can change it any more,
 * so those about an Old Practice then say what helps instead.
 */
export function unlessSigned<Result extends string>(
  result: Result,
  isFrozen: boolean,
): Result | `${Wrong}-signed` {
  const wrong: string = result;
  return isFrozen && (wrong === 'entry-rejected' || wrong === 'entry-twice')
    ? `${wrong}-signed`
    : result;
}
