import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { changedMigrations } from './check-migrations.mjs';

const FOLDER = 'server/src/main/resources/db/migration';
const RELEASE = `v1.0.0-${'a'.repeat(40)}`;

describe('released database changes', () => {
  /** @type {string} */
  let project;
  /** @param {string[]} command */
  const git = (...command) =>
    execFileSync(
      'git',
      [
        '-c',
        'user.name=Test',
        '-c',
        'user.email=test@example.com',
        '-c',
        'commit.gpgsign=false',
        ...command,
      ],
      { cwd: project },
    );
  /** @param {string} name */
  const file = (name) => join(project, FOLDER, name);

  beforeEach(() => {
    project = mkdtempSync(join(tmpdir(), 'filesacross-migrations-'));
    git('init', '--quiet');
    mkdirSync(join(project, FOLDER), { recursive: true });
    writeFileSync(file('V1__one.sql'), 'SELECT 1;\n');
    git('add', '.');
    git('commit', '--quiet', '--message', 'one');
  });

  afterEach(() => {
    rmSync(project, { recursive: true, force: true });
  });

  it('may change before the first release', () => {
    git('tag', 'v1-other');
    writeFileSync(file('V1__one.sql'), 'SELECT 2;\n');

    expect(changedMigrations(project)).toEqual({ release: undefined, problems: [] });
  });

  it('stay as they are, while new ones are welcome', () => {
    git('tag', RELEASE);
    writeFileSync(file('V2__two.sql'), 'SELECT 2;\n');

    expect(changedMigrations(project)).toEqual({ release: RELEASE, problems: [] });
  });

  it('are never edited, even by one space', () => {
    git('tag', RELEASE);
    writeFileSync(file('V1__one.sql'), 'SELECT 1; \n');

    expect(changedMigrations(project).problems).toEqual([
      `${FOLDER}/V1__one.sql was released, and is changed now`,
    ]);
  });

  it('are never renamed', () => {
    git('tag', RELEASE);
    renameSync(file('V1__one.sql'), file('V1__uno.sql'));

    expect(changedMigrations(project).problems).toEqual([
      `${FOLDER}/V1__one.sql was released, and is missing now`,
    ]);
  });
});
