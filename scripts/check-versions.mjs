/**
 * Every version is exact and locked, and outside GitHub Actions are fixed to a commit
 * (Q-42, Q-43). Maven's own versions are checked by the enforcer plugin in pom.xml.
 */
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';
import { isScalar, parseAllDocuments, visit } from 'yaml';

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
 * Every value under a key, wherever it is and however it is written.
 *
 * @param {string} text the content of a YAML file
 * @param {string[]} keys
 */
function valuesOf(text, keys) {
  /** @type {{ value: string, comment: string }[]} */
  const found = [];
  for (const document of parseAllDocuments(text)) {
    if (document.errors[0]) {
      throw document.errors[0];
    }
    visit(document, {
      Pair(_, { key, value }) {
        if (isScalar(key) && keys.includes(String(key.value)) && isScalar(value)) {
          found.push({ value: String(value.value), comment: value.comment?.trim() ?? '' });
        }
      },
    });
  }
  return found;
}

/**
 * @param {string} file
 * @param {string} text the content of a workflow
 */
export function looseActions(file, text) {
  return valuesOf(text, ['uses'])
    .filter(({ value }) => !value.startsWith('./'))
    .filter(
      ({ value, comment }) =>
        !/^[\w./-]+@[\da-f]{40}$/.test(value) || !/^v\d+\.\d+\.\d+$/.test(comment),
    )
    .map(({ value }) => `${file}: "${value}" needs a full commit and its version in a comment`);
}

/**
 * The images that a Dockerfile starts from, without "scratch" (nothing) and its own earlier stages.
 *
 * @param {string} text the content of a Dockerfile
 */
function imagesOfDockerfile(text) {
  const stages = new Set(['scratch']);
  const images = [];
  for (const [, image = '', stage] of text.matchAll(
    /^[ \t]*FROM[ \t]+(?:--\S+[ \t]+)*(\S+)(?:[ \t]+AS[ \t]+(\S+))?/gim,
  )) {
    if (!stages.has(image.toLowerCase())) {
      images.push(image);
    }
    if (stage) {
      stages.add(stage.toLowerCase());
    }
  }
  return images;
}

/** Without a checksum, only three numbers are exact, or two for PostgreSQL, which has no third. */
const EXACT_IMAGE =
  /^([\w./-]+:v?\d+\.\d+[\w.-]*@sha256:[\da-f]{64}|[\w./-]+:v?\d+\.\d+\.\d+|([\w./-]+\/)?postgres:\d+\.\d+)$/;

/**
 * Container images need an exact version, and PostgreSQL the same one everywhere.
 *
 * @param {Record<string, string>} files content by file name: YAML, a Dockerfile, or Java for the tests
 */
export function looseImages(files) {
  const problems = [];
  const databases = new Set();
  for (const [file, text] of Object.entries(files)) {
    const images = file.endsWith('.java')
      ? [...text.matchAll(/(?:new \w*Container|DockerImageName\.parse)\(\s*"([^"]+)"/g)].map(
          ([, image = '']) => image,
        )
      : file.endsWith('Dockerfile')
        ? imagesOfDockerfile(text)
        : valuesOf(text, ['image', 'container']).map(({ value }) => value);
    for (const image of images) {
      if (!EXACT_IMAGE.test(image)) {
        problems.push(`${file}: ${image} is not one exact version`);
      }
      if (/(^|\/)postgres(:|@|$)/.test(image)) {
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

/** Our own files. Installed BMAD files are left out. */
function projectFiles() {
  return execFileSync('git', ['ls-files', '--cached', '--others', '--exclude-standard', '-z'], {
    encoding: 'utf8',
  })
    .split('\0')
    .filter((file) => file && existsSync(file) && !/^(_bmad|\.agents|\.claude)\//.test(file));
}

export function allProblems() {
  const files = projectFiles();
  /** @param {RegExp} name */
  const matching = (name) => files.filter((file) => name.test(file));
  const workflows = matching(/^\.github\/(workflows\/[^/]+|actions\/.+\/action)\.ya?ml$/);
  const imageFiles = [
    ...workflows,
    ...matching(/(^|\/)[^/]*compose[^/]*\.ya?ml$|(^|\/)Dockerfile$|\.java$/),
  ];
  const wrapper = '.mvn/wrapper/maven-wrapper.properties';
  return [
    ...matching(/(^|\/)package\.json$/).flatMap((file) => looseLibraries(file, read(file))),
    ...unlockedLibraries(read('package-lock.json')),
    ...workflows.flatMap((file) => looseActions(file, read(file))),
    ...looseImages(Object.fromEntries(imageFiles.map((file) => [file, read(file)]))),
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
