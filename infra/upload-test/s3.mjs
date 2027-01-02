/**
 * Speaks to S3, or to its stand-in in the tests, with signed addresses only (AWS Signature Version 4).
 * Whoever holds such an address can do this one thing until it runs out, and needs no key.
 */
import { createHash, createHmac } from 'node:crypto';

/** S3 takes no smaller part, except as the last one. */
export const PART = 16 * 1024 * 1024;

/**
 * @typedef {{ key: string, secret: string, token?: string | undefined }} Access
 * @typedef {{ address: string, region: string, access: Access }} Store
 *   address: of one bucket, such as https://BUCKET.s3.ap-southeast-2.amazonaws.com
 */

/** As S3 wants it: everything but letters, digits and -._~ @param {string} text */
const encode = (text) =>
  encodeURIComponent(text).replace(
    /[!'()*]/g,
    (sign) => `%${sign.charCodeAt(0).toString(16).toUpperCase()}`,
  );

/** @param {string | Buffer} key @param {string} text */
const hmac = (key, text) => createHmac('sha256', key).update(text).digest();

/**
 * @param {Store} store
 * @param {string} method
 * @param {string} name of the object
 * @param {{ query?: Record<string, string>, length?: number, seconds?: number, now?: Date }} [options]
 *   length: the only size that S3 then takes
 */
export function sign(
  { address, region, access },
  method,
  name,
  { query = {}, length, seconds = 900, now = new Date() } = {},
) {
  const url = new URL(address);
  const path = `${url.pathname.replace(/\/$/, '')}/${name.split('/').map(encode).join('/')}`;
  const time = now.toISOString().replace(/[-:]|\.\d+/g, '');
  const scope = `${time.slice(0, 8)}/${region}/s3/aws4_request`;
  /** @type {[string, string][]} */
  const headers = [
    ...(length === undefined
      ? []
      : [/** @type {[string, string]} */ (['content-length', String(length)])]),
    ['host', url.host],
  ];
  const signed = headers.map(([header]) => header).join(';');
  const asked = Object.entries({
    ...query,
    'X-Amz-Algorithm': 'AWS4-HMAC-SHA256',
    'X-Amz-Credential': `${access.key}/${scope}`,
    'X-Amz-Date': time,
    'X-Amz-Expires': String(seconds),
    'X-Amz-SignedHeaders': signed,
    ...(access.token ? { 'X-Amz-Security-Token': access.token } : {}),
  })
    .map(([one, value]) => `${encode(one)}=${encode(value)}`)
    .sort()
    .join('&');
  const request = [
    method,
    path,
    asked,
    ...headers.map(([header, value]) => `${header}:${value}`),
    '',
    signed,
    'UNSIGNED-PAYLOAD',
  ].join('\n');
  const text = [
    'AWS4-HMAC-SHA256',
    time,
    scope,
    createHash('sha256').update(request).digest('hex'),
  ].join('\n');
  const key = scope
    .split('/')
    .reduce(
      (/** @type {string | Buffer} */ last, part) => hmac(last, part),
      `AWS4${access.secret}`,
    );
  return `${url.origin}${path}?${asked}&X-Amz-Signature=${hmac(key, text).toString('hex')}`;
}

/** What S3 answered when it did not do something. */
export class Refusal extends Error {
  /** @param {string} message @param {number} status @param {string} code */
  constructor(message, status, code) {
    super(message);
    this.status = status;
    this.code = code;
  }
}

/**
 * @param {Store} store
 * @param {string} method
 * @param {string} name
 * @param {{ query?: Record<string, string>, body?: string | Uint8Array<ArrayBuffer>, type?: string }} [options]
 */
export async function ask(store, method, name, { query = {}, body, type } = {}) {
  const answer = await fetch(sign(store, method, name, { query }), {
    method,
    ...(body === undefined ? {} : { body }),
    ...(type === undefined ? {} : { headers: { 'content-type': type } }),
  });
  const text = await answer.text();
  // S3 can say that a file was not put together although the status is 200.
  if (!answer.ok || text.includes('<Error>')) {
    // Never the address, which holds a signature.
    const code = valueOf(text, 'Code');
    throw new Refusal(
      `S3 refused ${method} ${name}: ${answer.status} ${code}`,
      answer.status,
      code,
    );
  }
  return text;
}

/** @param {string} xml @param {string} name */
export function valueOf(xml, name) {
  const [, value = ''] = new RegExp(`<${name}>([^<]*)</${name}>`).exec(xml) ?? [];
  return value.replaceAll('&quot;', '"').replaceAll('&#34;', '"').replaceAll('&amp;', '&');
}

/** @param {Store} store @param {string} name @returns {Promise<string>} the ID of the upload */
export async function start(store, name) {
  return valueOf(await ask(store, 'POST', name, { query: { uploads: '' } }), 'UploadId');
}

/**
 * The parts that have arrived. 500 MB are far fewer than the 1,000 that one answer can hold.
 *
 * @param {Store} store
 * @param {string} name
 * @param {string} upload
 */
export async function arrived(store, name, upload) {
  const xml = await ask(store, 'GET', name, { query: { uploadId: upload } });
  return xml
    .split('<Part>')
    .slice(1)
    .map((part) => ({
      number: Number(valueOf(part, 'PartNumber')),
      size: Number(valueOf(part, 'Size')),
      tag: valueOf(part, 'ETag'),
      time: new Date(valueOf(part, 'LastModified')),
    }));
}

/**
 * @param {Store} store
 * @param {string} name
 * @param {string} upload
 * @param {{ number: number, tag: string }[]} parts
 */
export async function complete(store, name, upload, parts) {
  const list = parts.map(
    ({ number, tag }) => `<Part><PartNumber>${number}</PartNumber><ETag>${tag}</ETag></Part>`,
  );
  await ask(store, 'POST', name, {
    query: { uploadId: upload },
    body: `<CompleteMultipartUpload>${list.join('')}</CompleteMultipartUpload>`,
  });
}

/** The size of each part. @param {number} size @param {number} [part] */
export const sizes = (size, part = PART) =>
  Array.from({ length: Math.ceil(size / part) }, (_, at) => Math.min(part, size - at * part));

/**
 * Everything the page needs for one file, and nothing more: a signed address for each part, and one
 * that lists which parts have arrived.
 *
 * @param {Store} store
 * @param {string} name
 * @param {number} size
 * @param {{ seconds: number, part?: number }} options
 */
export async function ticket(store, name, size, { seconds, part = PART }) {
  const uploadId = await start(store, name);
  return {
    name,
    size,
    uploadId,
    list: sign(store, 'GET', name, { query: { uploadId }, seconds }),
    parts: sizes(size, part).map((length, at) => ({
      length,
      address: sign(store, 'PUT', name, {
        query: { partNumber: String(at + 1), uploadId },
        length,
        seconds,
      }),
    })),
  };
}
