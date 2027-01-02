/** Reads the answer of osv-scanner and fails on high and critical problems (Q-40). */
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

/** From here a problem counts as high, on the CVSS scale of 0 to 10. */
const HIGH = 7;

/** The exit code for blocking problems. Node itself ends with 1 when it crashes. */
const BLOCKED = 3;

/**
 * @typedef {{ ids: string[], max_severity?: string }} Group
 * @typedef {{ package: { name: string, version: string }, groups?: Group[] }} Library
 * @typedef {{ results?: { packages: Library[] }[] | null }} Answer
 */

/**
 * A problem without a score counts as serious: harmful packages are reported that way.
 *
 * @param {Answer} answer
 */
export function knownProblems(answer) {
  return (answer.results ?? [])
    .flatMap(({ packages }) => packages)
    .flatMap(({ package: { name, version }, groups = [] }) =>
      groups.map(({ ids, max_severity: score }) => ({
        serious: !score || !(Number(score) < HIGH),
        text: `${name} ${version}: ${ids.join(', ')}, severity ${score === '' ? 'unknown' : (score ?? 'unknown')}`,
      })),
    );
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const answer = /** @type {Answer} */ (JSON.parse(readFileSync(process.argv[2] ?? '', 'utf8')));
  const problems = knownProblems(answer);
  for (const { serious, text } of problems) {
    console.log(`${serious ? 'BLOCKS' : 'note  '} ${text}`);
  }
  process.exit(problems.some(({ serious }) => serious) ? BLOCKED : 0);
}
