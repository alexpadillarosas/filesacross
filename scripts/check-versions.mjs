/**
 * Every version is exact and locked, and outside GitHub Actions are fixed to a commit
 * (Q-42, Q-43). Maven's own versions are checked by the enforcer plugin in pom.xml.
 */
import { readdirSync, readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

const EXACT = /^\d+\.\d+\.\d+(-[\w.]+)?$/;

/**
 * @param {string} file
 * @param {string} text the content of a package.json
 */
export function looseLibraries(file, text) {
  const manifest = /** @type {Record<string, Record<string, string> | undefined>} */ (
    JSON.parse(text)
  );
  return ['dependencies', 'devDependencies', 'optionalDependencies', 'peerDependencies'].flatMap(
    (kind) =>
      Object.entries(manifest[kind] ?? {})
        .filter(([, version]) => !EXACT.test(version))
        .map(([name, version]) => `${file}: ${name} "${version}" is not one exact version`),
  );
}

/**
 * A library inside the package of another one (inBundle) is covered by that one's checksum.
 *
 * @param {string} text the content of package-lock.json
 */
export function unlockedLibraries(text) {
  const { packages } =
    /** @type {{ packages: Record<string, { link?: boolean, inBundle?: boolean, resolved?: string, integrity?: string }> }} */ (
      JSON.parse(text)
    );
  return Object.entries(packages)
    .filter(([path, entry]) => path.includes('node_modules/') && !entry.link && !entry.inBundle)
    .filter(
      ([, entry]) => !entry.integrity || !entry.resolved?.startsWith('https://registry.npmjs.org/'),
    )
    .map(([path]) => `package-lock.json: ${path} has no checksum or another source`);
}

/**
 * @param {string} file
 * @param {string} text the content of a workflow
 */
export function looseActions(file, text) {
  return [...text.matchAll(/^\s*(?:-\s+)?["']?uses["']?\s*:\s*(.+?)\s*$/gm)]
    .map(([, used = '']) => used)
    .filter((used) => !used.startsWith('./'))
    .filter((used) => !/^[\w./-]+@[\da-f]{40} # v\d+\.\d+\.\d+$/.test(used))
    .map((used) => `${file}: "${used}" needs a full commit and its version in a comment`);
}

/**
 * Container images need an exact version, and PostgreSQL the same one everywhere.
 *
 * @param {Record<string, string>} files content by file name
 */
export function looseImages(files) {
  const problems = [];
  const databases = new Set();
  for (const [file, text] of Object.entries(files)) {
    const images = text.matchAll(
      /(?:image:\s*|PostgreSQLContainer\(\s*")((?:[\w.-]+\/)*[\w-]+(?::[\w.-]+)?(?:@sha256:[\da-f]{64})?)/g,
    );
    for (const [, image = ''] of images) {
      if (!/:v?\d+\.\d+(\.\d+)?(@|$)/.test(image)) {
        problems.push(`${file}: ${image} is not one exact version`);
      }
      if (image.startsWith('postgres:')) {
        databases.add(image);
      }
    }
  }
  if (databases.size !== 1) {
    problems.push(`PostgreSQL must have one version everywhere, not: ${[...databases].join(', ')}`);
  }
  return problems;
}

/** @param {string} file */
const read = (file) => readFileSync(file, 'utf8');

export function allProblems() {
  const { workspaces } = /** @type {{ workspaces: string[] }} */ (JSON.parse(read('package.json')));
  const manifests = ['package.json', ...workspaces.map((folder) => `${folder}/package.json`)];
  const workflows = readdirSync('.github/workflows').map((name) => `.github/workflows/${name}`);
  const wrapper = '.mvn/wrapper/maven-wrapper.properties';
  return [
    ...manifests.flatMap((file) => looseLibraries(file, read(file))),
    ...unlockedLibraries(read('package-lock.json')),
    ...workflows.flatMap((file) => looseActions(file, read(file))),
    ...looseImages(
      Object.fromEntries(
        [
          'compose.yaml',
          'scripts/scanners/compose.yaml',
          'server/src/test/java/com/filesacross/server/testing/TestDatabase.java',
        ].map((file) => [file, read(file)]),
      ),
    ),
    ...(/^distributionSha256Sum=[\da-f]{64}$/m.test(read(wrapper))
      ? []
      : [`${wrapper}: Maven has no checksum`]),
  ];
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const problems = allProblems();
  if (problems.length > 0) {
    console.error(problems.join('\n'));
    process.exit(1);
  }
  console.log('Every version is exact and locked');
}
