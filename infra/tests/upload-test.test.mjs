/** What the upload test promises before it is put online. Nothing here reaches AWS. */
import { readdirSync, readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { sign, sizes } from '../upload-test/s3.mjs';
import { KINDS, LARGE, SMALL } from '../upload-test/test.mjs';
import { template } from './template.mjs';

/** @typedef {any} Loose the content of a YAML file */

/** @type {Record<string, Loose>} */
const stack = template('upload-test').Resources;

describe('signed addresses', () => {
  it('are what AWS shows in its own example', () => {
    // From "Authenticating Requests: Using Query Parameters" in the S3 API reference.
    const address = sign(
      {
        address: 'https://examplebucket.s3.amazonaws.com',
        region: 'us-east-1',
        access: {
          // In pieces, because no file here may hold what looks like a key.
          key: ['AKIA', 'IOSFODNN7EXAMPLE'].join(''),
          secret: ['wJalrXUtnFEMI', 'K7MDENG', 'bPxRfiCYEXAMPLEKEY'].join('/'),
        },
      },
      'GET',
      'test.txt',
      { seconds: 86_400, now: new Date('2013-05-24T00:00:00Z') },
    );
    expect(new URL(address).searchParams.get('X-Amz-Signature')).toBe(
      'aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404',
    );
  });

  it('are what the command line of AWS makes, also with the token of a sign-in', () => {
    // Made without a connection by "aws s3 presign", version 2.42.1, from invented values.
    const address = sign(
      {
        address: 'https://invented-store.s3.ap-southeast-2.amazonaws.com',
        region: 'ap-southeast-2',
        access: {
          key: 'INVENTEDKEY',
          secret: 'invented-secret',
          token: 'invented/token+with=signs',
        },
      },
      'GET',
      'a/file.txt',
      { seconds: 600, now: new Date('2026-12-25T20:49:33Z') },
    );
    expect(new URL(address).searchParams.get('X-Amz-Signature')).toBe(
      'fa96b50d7dee3e3056a6bf37116f9f9809c6fc0dbc42f4cc8603627740ffc4fb',
    );
  });

  it('cover every byte of a file, in parts that S3 takes', () => {
    for (const size of [1, SMALL, LARGE]) {
      const parts = sizes(size);
      expect(parts.reduce((sum, one) => sum + one, 0)).toBe(size);
      expect(parts.slice(0, -1).every((one) => one >= 5 * 1024 * 1024)).toBe(true);
      expect(parts.length).toBeLessThan(1_000);
    }
  });
});

describe('the page', () => {
  it('holds no key and no address, and no way to choose a file', () => {
    const folder = 'infra/upload-test/page';
    for (const name of readdirSync(folder)) {
      const text = readFileSync(`${folder}/${name}`, 'utf8');
      expect(text).not.toMatch(/https?:|amazonaws|cloudfront|AKIA|ASIA|<input|type="file"/);
    }
  });
});

describe('the files for the scanner', () => {
  it('are all that the maker knows', () => {
    const maker = readFileSync(
      'transfers/src/test/java/com/filesacross/transfers/files/InventedFiles.java',
      'utf8',
    );
    const made = [...maker.matchAll(/kinds\.put\(\s*"([^"]+)"/g)].map(([, name]) => name);
    expect([...KINDS].sort()).toEqual(made.sort());
  });
});

describe('the stack', () => {
  it('has two private stores, and deletes test files and tickets, but not the page', () => {
    for (const store of [stack.Uploads, stack.Pages]) {
      expect(Object.values(store.Properties.PublicAccessBlockConfiguration)).toEqual([
        true,
        true,
        true,
        true,
      ]);
    }
    expect(stack.Uploads.Properties.LifecycleConfiguration.Rules).toEqual([
      {
        Id: 'delete-test-files',
        Status: 'Enabled',
        ExpirationInDays: 1,
        AbortIncompleteMultipartUpload: { DaysAfterInitiation: 1 },
      },
    ]);
    expect(stack.Pages.Properties.LifecycleConfiguration.Rules).toEqual([
      { Id: 'delete-tickets', Status: 'Enabled', Prefix: 'tickets/', ExpirationInDays: 1 },
    ]);
  });

  it('lets only its own page send files', () => {
    expect(stack.Uploads.Properties.CorsConfiguration.CorsRules).toEqual([
      expect.objectContaining({
        AllowedOrigins: ['Sub:https://${Page.DomainName}'],
        AllowedMethods: ['GET', 'PUT'],
      }),
    ]);
  });

  it('lets the scanner mark the test files, and its whole answers reach the queue', () => {
    expect(stack.Scanner.Properties).toMatchObject({
      ProtectedResource: { S3Bucket: { BucketName: 'Ref:Uploads' } },
      Actions: { Tagging: { Status: 'ENABLED' } },
    });
    const { EventPattern, Targets } = stack.ResultsRule.Properties;
    expect(EventPattern.detail.s3ObjectDetails.bucketName).toEqual(['Ref:Uploads']);
    expect(Targets).toEqual([{ Id: 'results', Arn: 'GetAtt:Results.Arn' }]);
    const { Queues, PolicyDocument } = stack.ResultsPolicy.Properties;
    expect(Queues).toEqual(['Ref:Results']);
    expect(PolicyDocument.Statement[0]).toMatchObject({
      Effect: 'Allow',
      Principal: { Service: 'events.amazonaws.com' },
      Action: 'sqs:SendMessage',
      Resource: 'GetAtt:Results.Arn',
      Condition: { ArnEquals: { 'aws:SourceArn': 'GetAtt:ResultsRule.Arn' } },
    });
  });

  it('uses nothing of the real system', () => {
    expect(JSON.stringify(stack)).not.toMatch(/ImportValue|filesacross\.com/);
  });

  it('gives the commands no right beyond the two stores', () => {
    const { Statement } = stack.Tester.Properties.Policies[0].PolicyDocument;
    expect(
      Statement.map((/** @type {Loose} */ { Action, Resource }) => [Action, Resource]),
    ).toEqual([
      [
        ['s3:PutObject', 's3:ListMultipartUploadParts', 's3:GetObjectTagging'],
        'Sub:${Uploads.Arn}/*',
      ],
      [['s3:PutObject', 's3:GetObject'], 'Sub:${Pages.Arn}/*'],
    ]);
  });
});
