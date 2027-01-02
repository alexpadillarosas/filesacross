/** Reads the result files of CodeQL in a folder and fails on serious findings (Q-41). */
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

/** From here a finding counts as high, on a scale of 0 to 10. */
const HIGH = 7;

/**
 * @typedef {{ id: string, properties?: { 'security-severity'?: string }, defaultConfiguration?: { level?: string } }} Rule
 * @typedef {{ rules?: Rule[] }} Part
 * @typedef {{ ruleId: string, level?: string, locations?: { physicalLocation?: { artifactLocation?: { uri?: string }, region?: { startLine?: number } } }[] }} Finding
 * @typedef {{ runs: { tool: { driver: Part, extensions?: Part[] }, results?: Finding[] }[] }} Sarif
 */

/** @param {Sarif} sarif */
export function findings(sarif) {
  return sarif.runs.flatMap(({ tool, results = [] }) => {
    const rules = new Map(
      [tool.driver, ...(tool.extensions ?? [])]
        .flatMap((part) => part.rules ?? [])
        .map((rule) => [rule.id, rule]),
    );
    return results.map(({ ruleId, level, locations }) => {
      const rule = rules.get(ruleId);
      const score = Number(rule?.properties?.['security-severity'] ?? 0);
      const place = locations?.[0]?.physicalLocation;
      return {
        serious: score >= HIGH || (level ?? rule?.defaultConfiguration?.level) === 'error',
        text: `${ruleId} in ${place?.artifactLocation?.uri ?? '?'}:${place?.region?.startLine ?? '?'}`,
      };
    });
  });
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const folder = process.argv[2] ?? '';
  const files = readdirSync(folder).filter((name) => name.endsWith('.sarif'));
  if (files.length === 0) {
    console.error('CodeQL left no result');
    process.exit(1);
  }
  const found = files.flatMap((name) =>
    findings(/** @type {Sarif} */ (JSON.parse(readFileSync(join(folder, name), 'utf8')))),
  );
  for (const { serious, text } of found) {
    console.log(`${serious ? 'BLOCKS' : 'note  '} ${text}`);
  }
  process.exit(found.some(({ serious }) => serious) ? 1 : 0);
}
