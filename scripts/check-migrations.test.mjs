import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, renameSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { changedMigrations } from './check-migrations.mjs';

const FOLDER = 'server/src/main/resources/db/migration';
const RELEASE = `v1.0.0-${'a'.repeat(40)}`;
const NEXT = `v1.1.0-${'b'.repeat(40)}`;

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

    expect(changedMigrations(project)).toEqual({ releases: [], problems: [] });
  });

  it('stay as they are, while new ones are welcome', () => {
    git('tag', RELEASE);
    writeFileSync(file('V2__two.sql'), 'SELECT 2;\n');

    expect(changedMigrations(project)).toEqual({ releases: [RELEASE], problems: [] });
  });

  it('are never edited, even by one space', () => {
    git('tag', RELEASE);
    writeFileSync(file('V1__one.sql'), 'SELECT 1; \n');

    expect(changedMigrations(project).problems).toEqual([
      `${FOLDER}/V1__one.sql differs from ${RELEASE}`,
    ]);
  });

  it('are never renamed', () => {
    git('tag', RELEASE);
    renameSync(file('V1__one.sql'), file('V1__uno.sql'));

    expect(changedMigrations(project).problems).toEqual([
      `${FOLDER}/V1__one.sql was in ${RELEASE}, and is missing now`,
    ]);
  });

  it('are compared with every release, not only the last', () => {
    git('tag', RELEASE);
    writeFileSync(file('V1__one.sql'), 'SELECT 3;\n');
    writeFileSync(file('V2__two.sql'), 'SELECT 2;\n');
    git('add', '.');
    git('commit', '--quiet', '--message', 'two');
    git('tag', NEXT);

    expect(changedMigrations(project)).toEqual({
      releases: [RELEASE, NEXT],
      problems: [`${FOLDER}/V1__one.sql differs from ${RELEASE}`],
    });
    writeFileSync(file('V2__two.sql'), 'SELECT 4;\n');
    expect(changedMigrations(project).problems).toContain(
      `${FOLDER}/V2__two.sql differs from ${NEXT}`,
    );
  });

  it('are protected even when their release failed after the database update', () => {
    git('tag', `database-${RELEASE}`);
    writeFileSync(file('V1__one.sql'), 'SELECT 2;\n');

    expect(changedMigrations(project).problems).toEqual([
      `${FOLDER}/V1__one.sql differs from database-${RELEASE}`,
    ]);
  });

  it("can't be compared in a copy with only a part of the history", () => {
    git('commit', '--quiet', '--allow-empty', '--message', 'two');
    const copy = mkdtempSync(join(tmpdir(), 'filesacross-shallow-'));
    try {
      git('clone', '--quiet', '--depth', '1', pathToFileURL(project).href, copy);
      expect(changedMigrations(copy).problems).toEqual([expect.stringContaining('Only part')]);
    } finally {
      rmSync(copy, { recursive: true, force: true });
    }
  });
});
