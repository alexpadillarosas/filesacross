/**
 * A released database change is never edited, renamed or removed (Q-6): the files of the last
 * release must still be here, unchanged. Release tags are made by .github/workflows/release.yml.
 */
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const FOLDER = 'server/src/main/resources/db/migration';
const RELEASE = /^v\d+\.\d+\.\d+-[\da-f]{40}$/;

/**
 * @param {string} project the folder of the repository
 * @returns {{ release: string | undefined, problems: string[] }}
 */
export function changedMigrations(project) {
  /** @param {string[]} command */
  const git = (...command) =>
    execFileSync('git', command, { cwd: project, encoding: 'utf8' }).trim();
  if (git('rev-parse', '--is-shallow-repository') === 'true') {
    return {
      release: undefined,
      problems: ["Only part of the history is here, so it can't be checked"],
    };
  }
  const release = git('tag', '--merged', 'HEAD', '--sort=-creatordate', '--list', 'v*')
    .split('\n')
    .find((tag) => RELEASE.test(tag));
  if (release === undefined) {
    return { release, problems: [] };
  }
  const problems = git('ls-tree', '-r', '--name-only', release, '--', FOLDER)
    .split('\n')
    .filter((file) => file !== '')
    .flatMap((file) => {
      const now = join(project, file);
      if (!existsSync(now)) {
        return [`${file} was released, and is missing now`];
      }
      const released = execFileSync('git', ['show', `${release}:${file}`], { cwd: project });
      return released.equals(readFileSync(now)) ? [] : [`${file} was released, and is changed now`];
    });
  return { release, problems };
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const { release, problems } = changedMigrations('.');
  if (problems.length > 0) {
    console.error(problems.join('\n'));
    process.exit(1);
  }
  console.log(
    release === undefined
      ? 'There is no release yet, so no database change is fixed'
      : `The database changes of ${release} are unchanged`,
  );
}
