import { readFileSync } from 'node:fs';
import { parse } from 'yaml';

/**
 * One of our CloudFormation files, for the tests. CloudFormation's short forms, such as !Ref, become
 * the text of their value.
 *
 * @param {string} name
 * @returns {any}
 */
export function template(name) {
  const tags = ['Ref', 'Sub', 'GetAtt', 'ImportValue'].map((short) => ({
    tag: `!${short}`,
    resolve: (/** @type {string} */ value) => `${short}:${value}`,
  }));
  const lists = ['Equals', 'If', 'Not'].map((short) => ({
    tag: `!${short}`,
    collection: /** @type {const} */ ('seq'),
    resolve: (/** @type {any} */ value) => value,
  }));
  return parse(readFileSync(`infra/${name}.yaml`, 'utf8'), { customTags: [...tags, ...lists] });
}
