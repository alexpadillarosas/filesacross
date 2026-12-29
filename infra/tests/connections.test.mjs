/** The server can't take every connection of its database. */
import { readFileSync } from 'node:fs';
import { expect, it } from 'vitest';

/**
 * @param {string} file
 * @param {RegExp} setting
 */
function numberIn(file, setting) {
  const found = [...readFileSync(file, 'utf8').matchAll(setting)].map(([, value]) => Number(value));
  expect(found, file).toHaveLength(1);
  return found[0] ?? Number.NaN;
}

it('leaves connections for database changes, backups and an administrator', () => {
  const server = numberIn(
    'server/src/main/resources/application.properties',
    /^quarkus\.datasource\.jdbc\.max-size=(\d+)$/gm,
  );
  const database = numberIn('infra/server/etc/postgresql.conf', /^max_connections = (\d+)$/gm);
  // PostgreSQL keeps three of them for itself.
  expect(database - server).toBeGreaterThanOrEqual(10);
});
