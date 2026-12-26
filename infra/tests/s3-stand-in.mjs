/** MinIO in place of S3, for the upload test. It shows nothing about the real rights, CORS or scanner. */
import { execFileSync, spawnSync } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { setTimeout as pause } from 'node:timers/promises';
import { parse } from 'yaml';

/** @param {string[]} command */
const docker = (...command) => execFileSync('docker', command, { encoding: 'utf8' });

/**
 * @param {string} name of the container, which nothing else may have
 * @param {string[]} buckets
 */
export async function startStandIn(name, buckets) {
  /** @type {{ services: { s3: { image: string } } }} */
  const { services } = parse(readFileSync('infra/tests/compose.yaml', 'utf8'));
  const access = { key: 'invented', secret: randomBytes(20).toString('hex') };
  const region = 'ap-southeast-2';
  const interrupted = () => {
    stop();
    process.exit(1);
  };
  const signals = /** @type {const} */ (['SIGINT', 'SIGTERM', 'SIGHUP']);
  const stop = () => {
    for (const signal of signals) process.off(signal, interrupted);
    spawnSync('docker', ['rm', '--force', '--volumes', name]);
  };
  for (const signal of signals) process.on(signal, interrupted);
  try {
    docker(
      ...['run', '--detach', '--name', name, '--user', '0', '--volume', '/store'],
      ...['--publish', '127.0.0.1::9000', '--env', `MINIO_ROOT_USER=${access.key}`],
      ...['--env', `MINIO_ROOT_PASSWORD=${access.secret}`, '--env', `MINIO_REGION=${region}`],
      ...['--entrypoint', 'minio', services.s3.image, 'server', '/store', '--address', ':9000'],
    );
    const port = docker('port', name, '9000').trim().split(':').pop() ?? '';
    const origin = `http://127.0.0.1:${port}`;
    const own = `MC_HOST_own=http://${access.key}:${access.secret}@127.0.0.1:9000`;
    for (const bucket of buckets) {
      for (let tries = 0; ; tries++) {
        const { status, stderr } = spawnSync(
          'docker',
          ['exec', '-e', own, name, 'mc', 'mb', '--ignore-existing', `own/${bucket}`],
          { encoding: 'utf8' },
        );
        if (status === 0) break;
        if (tries > 100) throw new Error(`The stand-in for S3 did not start: ${stderr}`);
        await pause(200);
      }
    }
    return {
      origin,
      stop,
      /** As the scanner does it. @param {string} bucket @param {string} file @param {string} marks */
      mark: (bucket, file, marks) => {
        docker('exec', '-e', own, name, 'mc', 'tag', 'set', `own/${bucket}/${file}`, marks);
      },
      /** @param {string} bucket */
      store: (bucket) => ({ address: `${origin}/${bucket}`, region, access }),
    };
  } catch (problem) {
    stop();
    throw problem;
  }
}
