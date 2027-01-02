/** The commands of the upload test get a file from the real maker. scripts/check-java.sh runs this. */
import assert from 'node:assert/strict';
import { it } from 'node:test';
import { make } from '../upload-test/test.mjs';

it('makes a file in Java, only in memory', () => {
  const start = new TextDecoder().decode(make('letter.pdf').subarray(0, 5));
  assert.equal(start, '%PDF-');
  assert.throws(() => make('unknown'), /One of these/);
});
