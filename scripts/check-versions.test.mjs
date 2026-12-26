import { describe, expect, it } from 'vitest';
import {
  allProblems,
  looseActions,
  looseImages,
  looseLibraries,
  unlockedLibraries,
} from './check-versions.mjs';

const commit = 'a'.repeat(40);

describe('versions', () => {
  it('are all exact in this repository', () => {
    expect(allProblems()).toEqual([]);
  });

  it.each(['^1.2.3', '~1.2.3', '>=1.2.3', '1.x', '1.2', '*', 'latest', 'github:a/b'])(
    'of a library may not be "%s"',
    (version) => {
      const manifest = JSON.stringify({ devDependencies: { good: '1.2.3', bad: version } });
      expect(looseLibraries('package.json', manifest)).toHaveLength(1);
    },
  );

  it('are locked with a checksum, from the official source', () => {
    const resolved = 'https://registry.npmjs.org/good/-/good-1.0.0.tgz';
    const lock = JSON.stringify({
      packages: {
        '': {},
        'staff-app': {},
        'node_modules/staff-app': { link: true },
        'node_modules/good': { resolved, integrity: 'sha512-x' },
        'node_modules/unchecked': { resolved },
        'node_modules/elsewhere': { resolved: 'https://elsewhere.example/x', integrity: 'x' },
      },
    });
    expect(unlockedLibraries(lock)).toHaveLength(2);
  });

  it.each([
    'actions/checkout@v7',
    'actions/checkout@main',
    `actions/checkout@${commit}`,
    `actions/checkout@${commit.slice(1)} # v7.0.1`,
  ])('of an action may not be "%s"', (used) => {
    expect(looseActions('x.yml', `    steps:\n      - uses: ${used}\n`)).toHaveLength(1);
    expect(looseActions('x.yml', `      - name: x\n        uses: ${used}\n`)).toHaveLength(1);
    expect(
      looseActions('x.yml', `steps: [{ name: x, uses: "${used.replace(/ #.*/, '')}" }]`),
    ).toHaveLength(1);
  });

  it('of an action may be a commit or a file of this repository', () => {
    const text = `- uses: a/b/c@${commit} # v1.2.3\n- uses: ./.github/workflows/security.yml\n`;
    expect(looseActions('x.yml', text)).toEqual([]);
  });

  it('of the images in a Dockerfile are exact too', () => {
    const database = { 'a.yaml': 'image: postgres:18.7' };
    /** @param {string} text */
    const problems = (text) => looseImages({ ...database, 'x/Dockerfile': text });
    const digest = `@sha256:${'a'.repeat(64)}`;
    expect(problems(`# note\nFROM python:3.13.18-slim-trixie${digest}\nRUN x\n`)).toEqual([]);
    expect(problems(`FROM amazonlinux:2023.12.20261217.0${digest}\n`)).toEqual([]);
    expect(problems('FROM python:3-slim\n')).toHaveLength(1);
    expect(problems('FROM python:3.13-slim\n')).toHaveLength(1);
    expect(problems('FROM python:3.13\n')).toHaveLength(1);
    expect(problems('FROM --platform=linux/arm64 python AS x\n')).toHaveLength(1);
    expect(problems(`FROM a:1.2${digest} AS Build\nFROM scratch\nFROM build\n`)).toEqual([]);
    expect(problems('FROM build\nFROM a:1.2.3 AS build\n')).toHaveLength(1);
  });

  it('of images are exact, with one PostgreSQL', () => {
    expect(looseImages({ 'a.yaml': 'image: postgres:18.7' })).toEqual([]);
    expect(looseImages({ 'a.yaml': 'image: postgres:18' })).toHaveLength(1);
    expect(looseImages({ 'a.yaml': 'image: postgres' })).toHaveLength(1);
    for (const loose of [
      'image: "postgres:18"',
      "x: { image: 'postgres:18' }",
      'container: node:26',
    ]) {
      expect(looseImages({ 'a.yaml': loose, 'b.yaml': 'image: postgres:18.7' })).not.toEqual([]);
    }
    expect(
      looseImages({
        'a.yaml': 'image: postgres:18.7',
        'B.java': 'new PostgreSQLContainer("postgres:18.6")',
      }),
    ).toHaveLength(1);
  });
});
