/**
 * A released database change is never edited, renamed or removed (Q-6). The files of every version
 * whose changes may have run on the server must still be here, unchanged. That includes releases
 * that failed afterwards, because their database changes stay. release.yml makes these tags:
 *   database-v<version>   before the server is asked to install it
 *   v<version>            after it worked
 */
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const FOLDER = 'server/src/main/resources/db/migration';
const RELEASE = /^(database-)?v\d+\.\d+\.\d+-[\da-f]{40}$/;

/**
 * @param {string} project the folder of the repository
 * @returns {{ releases: string[], problems: string[] }}
 */
export function changedMigrations(project) {
  /** @param {string[]} command */
  const git = (...command) =>
    execFileSync('git', command, { cwd: project, encoding: 'utf8' }).trim();
  if (git('rev-parse', '--is-shallow-repository') === 'true') {
    return { releases: [], problems: ["Only part of the history is here, so it can't be checked"] };
  }
  const releases = git('tag', '--merged', 'HEAD', '--sort=version:refname')
    .split('\n')
    .filter((tag) => RELEASE.test(tag));
  const problems = releases.flatMap((release) =>
    git('ls-tree', '-r', '--name-only', release, '--', FOLDER)
      .split('\n')
      .filter((file) => file !== '')
      .flatMap((file) => {
        const now = join(project, file);
        if (!existsSync(now)) {
          return [`${file} was in ${release}, and is missing now`];
        }
        const released = execFileSync('git', ['show', `${release}:${file}`], { cwd: project });
        return released.equals(readFileSync(now)) ? [] : [`${file} differs from ${release}`];
      }),
  );
  return { releases, problems };
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const { releases, problems } = changedMigrations('.');
  if (problems.length > 0) {
    console.error(problems.join('\n'));
    process.exit(1);
  }
  console.log(
    releases.length === 0
      ? 'There is no release yet, so no database change is fixed'
      : `The database changes of ${releases.length} release tags are unchanged`,
  );
}
