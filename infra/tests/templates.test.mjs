/** What the CloudFormation files and the release workflow promise, read from the files themselves. */
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { parse } from 'yaml';
import { template } from './template.mjs';

/** @typedef {any} Loose the content of a YAML file */

const read = (/** @type {string} */ file) => readFileSync(file, 'utf8');

/**
 * @param {Loose} content
 * @param {string} type
 * @returns {Loose[]}
 */
const ofType = (content, type) =>
  Object.values(content.Resources).filter((/** @type {Loose} */ { Type }) => Type === type);

const budget = template('budget');
const backup = template('backup');
const evidence = template('evidence');
const changes = template('changes');
const records = template('records');
const server = template('server');
const release = template('github-release');
const email = template('email');

describe('the server', () => {
  it('can be reached only on 80 and 443', () => {
    const [firewall, ...others] = ofType(server, 'AWS::EC2::SecurityGroup');
    expect(others).toEqual([]);
    const open = firewall.Properties.SecurityGroupIngress.map((/** @type {Loose} */ rule) => [
      rule.IpProtocol,
      rule.FromPort,
      rule.ToPort,
    ]);
    expect(open).toEqual([
      ['tcp', 443, 443],
      ['tcp', 80, 80],
    ]);
    // No rule beside the group, and no key for SSH.
    expect(ofType(server, 'AWS::EC2::SecurityGroupIngress')).toEqual([]);
    const [machine, ...more] = ofType(server, 'AWS::EC2::Instance');
    expect(more).toEqual([]);
    expect(machine.Properties.NetworkInterfaces[0].GroupSet).toEqual(['Ref:Firewall']);
    expect(machine.Properties).not.toHaveProperty('KeyName');
  });

  it('is a small ARM server in Sydney', () => {
    expect(server.Parameters.InstanceType.Default).toBe('t4g.small');
    expect(server.Rules.OnlySydney.Assertions[0].Assert).toContain('ap-southeast-2');
  });

  it('requires IMDSv2', () => {
    const [launch] = ofType(server, 'AWS::EC2::LaunchTemplate');
    expect(launch.Properties.LaunchTemplateData.MetadataOptions).toMatchObject({
      HttpTokens: 'required',
      HttpPutResponseHopLimit: 1,
    });
    expect(server.Resources.Server.Properties.LaunchTemplate.LaunchTemplateId).toBe(
      'Ref:ServerTemplate',
    );
  });

  it('has only encrypted disks, and the one of the database is kept', () => {
    const { DataDisk, Server, DataDiskConnection } = server.Resources;
    expect(ofType(server, 'AWS::EC2::Volume')).toEqual([DataDisk]);
    expect(DataDisk.Properties.Encrypted).toBe(true);
    expect(DataDisk).toMatchObject({ DeletionPolicy: 'Retain', UpdateReplacePolicy: 'Retain' });
    // Only another disk, named by hand, takes its place. Switching the server off never does.
    expect(DataDisk.Condition).toBe('NewDataDisk');
    expect(server.Conditions.NewDataDisk).toEqual(['Ref:ExistingDataDisk', '']);
    expect(DataDiskConnection.Properties.VolumeId).toEqual([
      'NewDataDisk',
      'Ref:DataDisk',
      'Ref:ExistingDataDisk',
    ]);
    for (const { Ebs } of Server.Properties.BlockDeviceMappings) {
      expect(Ebs.Encrypted).toBe(true);
    }
  });

  it('keeps its logs for 90 days', () => {
    const logs = ofType(server, 'AWS::Logs::LogGroup');
    expect(logs.map(({ Properties }) => Properties.RetentionInDays)).toEqual([90, 90, 90, 90]);
    const names = logs.map(({ Properties }) => Properties.LogGroupName);
    const agent = JSON.parse(read('infra/server/etc/cloudwatch-agent.json'));
    for (const file of agent.logs.logs_collected.files.collect_list) {
      expect(names).toContain(file.log_group_name);
    }
  });

  it('is ready only when its set-up says so', () => {
    const { Setup, Server } = server.Resources;
    expect(Setup.DependsOn).toEqual(['Server', 'DataDiskConnection', 'AddressConnection']);
    const [script] = Server.Properties.UserData['Fn::Base64']['Fn::Sub'];
    expect(script).toMatch(/trap finish EXIT[^]*setup\.sh all\n$/);
    expect(script).toContain("'${SetupResult}'");
  });

  it('may read only its own three passwords, the passphrase of the backups and the keys of its links', () => {
    const statements = server.Resources.ServerRole.Properties.Policies[0].PolicyDocument.Statement;
    const reading = statements.filter((/** @type {Loose} */ { Action }) =>
      [Action].flat().some((action) => /^ssm:(Get|\*)|^\*/.test(action)),
    );
    expect(reading).toHaveLength(1);
    expect(reading[0].Resource).toEqual([
      expect.stringMatching(/:parameter\/filesacross\/production\/db-password$/),
      expect.stringMatching(/:parameter\/filesacross\/production\/migration-db-password$/),
      expect.stringMatching(/:parameter\/filesacross\/production\/disposal-db-password$/),
      expect.stringMatching(/:parameter\/filesacross\/production\/backup-passphrase$/),
      expect.stringMatching(/:parameter\/filesacross\/production\/link-key-\*$/),
    ]);
    const [script] = server.Resources.Server.Properties.UserData['Fn::Base64']['Fn::Sub'];
    // Another one only for a server that is built after the key was replaced.
    expect(script).toContain('\nLINK_KEY_VERSION=${LinkKeyVersion}\n');
    expect(server.Parameters.LinkKeyVersion).toMatchObject({
      Type: 'Number',
      MinValue: 1,
      Default: 1,
    });
    // None of the ready-made ones of AWS, which allow more.
    expect(server.Resources.ServerRole.Properties.ManagedPolicyArns).toEqual([
      'ImportValue:filesacross-backup-rights',
      'ImportValue:filesacross-evidence-rights',
      'ImportValue:filesacross-changes-rights',
      ['HasIncomingStore', 'ImportValue:filesacross-records-rights', 'Ref:AWS::NoValue'],
    ]);
  });

  it('encrypts the secrets of authenticator apps with a key of its own, which is kept', () => {
    const { AuthenticatorKey, ServerRole, Server } = server.Resources;
    expect(ofType(server, 'AWS::KMS::Key')).toEqual([AuthenticatorKey]);
    expect(AuthenticatorKey).toMatchObject({
      DeletionPolicy: 'RetainExceptOnCreate',
      UpdateReplacePolicy: 'Retain',
      Properties: { EnableKeyRotation: true },
    });
    const rights = ServerRole.Properties.Policies[0].PolicyDocument.Statement.filter(
      (/** @type {Loose} */ { Action }) => /kms:|\*/.test([Action].flat().join()),
    );
    expect(rights).toEqual([
      {
        Sid: 'UseTheAuthenticatorKey',
        Effect: 'Allow',
        Action: ['kms:Encrypt', 'kms:Decrypt'],
        Resource: 'GetAtt:AuthenticatorKey.Arn',
        Condition: { StringEquals: { 'kms:EncryptionContext:purpose': 'authenticator' } },
      },
    ]);
    const [script] = Server.Properties.UserData['Fn::Base64']['Fn::Sub'];
    expect(script).toContain('\nAUTHENTICATOR_KEY=${AuthenticatorKey.Arn}\n');
  });

  it('has the same Caddy as the tests', () => {
    const [, tested] = /caddy:([\d.]+)@/.exec(read('infra/tests/compose.yaml')) ?? [];
    expect(read('infra/server/packages.sh')).toContain(`\nCADDY_VERSION=${tested ?? '?'}\n`);
  });
});

describe('the backups', () => {
  const { Backups, BackupKey, BackupRights } = backup.Resources;
  const own = server.Resources.ServerRole.Properties.Policies[0].PolicyDocument.Statement;
  const rights = BackupRights.Properties.PolicyDocument.Statement;
  /** @param {string} effect */
  const withEffect = (effect) =>
    [...own, ...rights].filter((/** @type {Loose} */ { Effect }) => Effect === effect);

  it('are private, encrypted with their own key, and kept with their older versions', () => {
    const { Properties } = Backups;
    expect(ofType(backup, 'AWS::S3::Bucket')).toEqual([Backups]);
    expect(Properties.VersioningConfiguration).toEqual({ Status: 'Enabled' });
    expect(new Set(Object.values(Properties.PublicAccessBlockConfiguration))).toEqual(
      new Set([true]),
    );
    const [encryption] = Properties.BucketEncryption.ServerSideEncryptionConfiguration;
    expect(encryption.ServerSideEncryptionByDefault).toEqual({
      SSEAlgorithm: 'aws:kms',
      KMSMasterKeyID: 'GetAtt:BackupKey.Arn',
    });
    for (const kept of [Backups, BackupKey]) {
      expect(kept).toMatchObject({
        DeletionPolicy: 'RetainExceptOnCreate',
        UpdateReplacePolicy: 'Retain',
      });
    }
  });

  it('are gone within 30 days, and no backup in use is ever removed by its age', () => {
    const rules = Backups.Properties.LifecycleConfiguration.Rules;
    for (const rule of rules) {
      expect(rule.Status).toBe('Enabled');
      expect(rule).not.toHaveProperty('Prefix');
      expect(rule).not.toHaveProperty('ExpirationInDays');
    }
    const [{ NoncurrentVersionExpiration }] = rules;
    const settings = read('infra/server/etc/pgbackrest.conf');
    expect(settings).toMatch(/^repo1-retention-full-type=time$/m);
    const kept = Number(/^repo1-retention-full=(\d+)$/m.exec(settings)?.[1]);
    expect(kept).toBe(14);
    const hours = Number(
      /-ge \$\(\((\d+) \* 3600\)\)/.exec(read('infra/server/bin/make-backup'))?.[1],
    );
    const untilNextFull = Math.ceil(hours / 24);
    // Then a day until the next run, and a day for S3 itself. One night may fail.
    expect(
      kept + untilNextFull + 1 + Number(NoncurrentVersionExpiration.NoncurrentDays) + 1 + 1,
    ).toBeLessThanOrEqual(30);
  });

  it('can never be deleted for good by the server, nor can their rules be changed', () => {
    // Every right on S3 that the server has anywhere, by name. A "*" would show here too.
    const allowed = withEffect('Allow').flatMap(({ Action, NotAction }) => {
      expect(NotAction).toBeUndefined();
      return [Action].flat();
    });
    expect(
      allowed.filter((action) => !/^(ssm|ssmmessages|ec2messages|logs):\w+$/.test(action)),
    ).toEqual([
      'kms:Encrypt', // the secrets of authenticator apps
      'kms:Decrypt',
      's3:GetObject', // the packages of releases
      's3:ListBucket',
      's3:ListBucketVersions',
      's3:GetObject',
      's3:GetObjectVersion',
      's3:PutObject',
      's3:DeleteObject',
      'kms:Decrypt',
      'kms:GenerateDataKey',
    ]);
    const [refused, ...others] = withEffect('Deny');
    expect(others).toEqual([]);
    expect(refused.Resource).toEqual(['GetAtt:Backups.Arn', 'Sub:${Backups.Arn}/*']);
    expect(refused).not.toHaveProperty('Condition');
    for (const never of [
      's3:DeleteObjectVersion',
      's3:DeleteBucket',
      's3:PutLifecycleConfiguration',
      's3:PutBucketVersioning',
      's3:PutBucketPolicy',
      's3:*',
    ]) {
      expect(refused.NotAction).not.toContain(never);
    }
  });

  it('go to the store that the server is told about', () => {
    const [script, values] = server.Resources.Server.Properties.UserData['Fn::Base64']['Fn::Sub'];
    expect(script).toContain('\nBACKUPS_BUCKET=${BackupsBucket}\n');
    expect(values.BackupsBucket).toBe('ImportValue:filesacross-backups-bucket');
    expect(backup.Outputs.BackupsBucket.Export.Name).toBe('filesacross-backups-bucket');
    expect(backup.Outputs.BackupRightsArn.Export.Name).toBe('filesacross-backup-rights');
  });

  it('are made by the server before it is switched off, which never deletes it', () => {
    expect(server.Resources.Server.Properties.InstanceInitiatedShutdownBehavior).toBe('stop');
  });
});

describe('the signed forms', () => {
  const { Evidence, EvidenceKey, EvidencePolicy, EvidenceRights } = evidence.Resources;
  const rights = EvidenceRights.Properties.PolicyDocument.Statement;

  it('are private, encrypted with their own key, and can be locked', () => {
    const { Properties } = Evidence;
    expect(evidence.Rules.OnlySydney.Assertions[0].Assert).toContain('ap-southeast-2');
    expect(ofType(evidence, 'AWS::S3::Bucket')).toEqual([Evidence]);
    expect(Properties.VersioningConfiguration).toEqual({ Status: 'Enabled' });
    expect(Properties.ObjectLockEnabled).toBe(true);
    // A rule for every file would also lock those that nobody signed. The server locks the others.
    expect(Properties).not.toHaveProperty('ObjectLockConfiguration');
    expect(new Set(Object.values(Properties.PublicAccessBlockConfiguration))).toEqual(
      new Set([true]),
    );
    const [encryption] = Properties.BucketEncryption.ServerSideEncryptionConfiguration;
    expect(encryption.ServerSideEncryptionByDefault).toEqual({
      SSEAlgorithm: 'aws:kms',
      KMSMasterKeyID: 'GetAtt:EvidenceKey.Arn',
    });
    for (const kept of [Evidence, EvidenceKey]) {
      expect(kept).toMatchObject({
        DeletionPolicy: 'RetainExceptOnCreate',
        UpdateReplacePolicy: 'Retain',
      });
    }
  });

  it('never disappear by their age, and are gone within 30 days once they are removed', () => {
    const rules = Evidence.Properties.LifecycleConfiguration.Rules;
    for (const rule of rules) {
      expect(rule.Status).toBe('Enabled');
      expect(rule).not.toHaveProperty('Expiration');
      expect(rule).not.toHaveProperty('ExpirationInDays');
    }
    expect(Number(rules[0].NoncurrentVersionExpiration.NoncurrentDays) + 1).toBeLessThanOrEqual(30);
  });

  it('never take the place of another one', () => {
    const [encrypted, once, ...others] = EvidencePolicy.Properties.PolicyDocument.Statement;
    expect(others).toEqual([]);
    expect(encrypted.Condition).toEqual({ Bool: { 'aws:SecureTransport': 'false' } });
    expect(once).toMatchObject({
      Effect: 'Deny',
      Principal: '*',
      Action: 's3:PutObject',
      Resource: 'Sub:${Evidence.Arn}/*',
      Condition: {
        Null: { 's3:if-none-match': 'true' },
        Bool: { 's3:ObjectCreationOperation': 'true' },
      },
    });
    expect(read('infra/server/bin/file-one')).toContain("--if-none-match '*'");
  });

  it('can never be deleted for good or unlocked by the server', () => {
    /** @param {string} effect */
    const withEffect = (effect) =>
      rights.filter((/** @type {Loose} */ { Effect }) => Effect === effect);
    expect(
      withEffect('Allow').flatMap((/** @type {Loose} */ { Action }) => [Action].flat()),
    ).toEqual([
      's3:ListBucket',
      's3:GetObject',
      's3:PutObject',
      's3:DeleteObject',
      's3:PutObjectRetention',
      'kms:Decrypt',
      'kms:GenerateDataKey',
    ]);
    const [longer, refused, ...others] = withEffect('Deny');
    expect(longer.Sid).toBe('NoLongerLock');
    expect(others).toEqual([]);
    expect(refused).not.toHaveProperty('Condition');
    expect(refused.Resource).toEqual(['GetAtt:Evidence.Arn', 'Sub:${Evidence.Arn}/*']);
    expect(refused.NotAction).toEqual([
      's3:ListBucket',
      's3:GetObject',
      's3:PutObject',
      's3:DeleteObject',
      's3:PutObjectRetention',
    ]);
  });

  it('are locked for 35 days at a time, and never for good', () => {
    const lock = rights.find((/** @type {Loose} */ { Sid }) => Sid === 'LockSignedForms');
    expect(lock.Resource).toBe('Sub:${Evidence.Arn}/*');
    const limits = Object.entries(lock.Condition);
    expect(limits.map(([test]) => test)).toEqual(['NumericLessThanEquals']);
    const limit = lock.Condition.NumericLessThanEquals;
    expect(Object.keys(limit)).toEqual(['s3:object-lock-remaining-retention-days']);
    // Also when something else gives the right to lock without a limit.
    expect(rights.find((/** @type {Loose} */ { Sid }) => Sid === 'NoLongerLock')).toEqual({
      Sid: 'NoLongerLock',
      Effect: 'Deny',
      Action: 's3:PutObjectRetention',
      Resource: lock.Resource,
      Condition: { NumericGreaterThan: limit },
    });
    const program = read('infra/server/bin/file-one');
    const [, days] = /date -u -d '(\d+) days'/.exec(program) ?? [];
    // AWS may count the day that has begun as a whole one.
    expect(Number(Object.values(limit)[0])).toBe(Number(days) + 1);
    const [, told] =
      /LOCKED = Duration\.ofDays\((\d+)\)/.exec(
        read('core/src/main/java/com/filesacross/core/files/FileStore.java'),
      ) ?? [];
    expect(told).toBe(days);
    expect(program).toContain('Mode=GOVERNANCE,');
    expect(program).not.toMatch(/Mode=COMPLIANCE|bypass/i);
  });

  it('go to the store that the server is told about', () => {
    const [script, values] = server.Resources.Server.Properties.UserData['Fn::Base64']['Fn::Sub'];
    expect(script).toContain('\nEVIDENCE_BUCKET=${EvidenceBucket}\n');
    expect(values.EvidenceBucket).toBe('ImportValue:filesacross-evidence-bucket');
    expect(evidence.Outputs.EvidenceBucket.Export.Name).toBe('filesacross-evidence-bucket');
    expect(evidence.Outputs.EvidenceRightsArn.Export.Name).toBe('filesacross-evidence-rights');
  });

  it('are waited for by the server for longer than the program behind it may take', () => {
    const store = read('server/src/main/java/com/filesacross/server/aws/S3FileStore.java');
    const [, most] =
      /RuntimeMaxSec=(\d+)/.exec(read('infra/server/units/filesacross-files@.service')) ?? [];
    const [, waits] = /Duration\.ofSeconds\(\d+\), Duration\.ofSeconds\((\d+)\)/.exec(store) ?? [];
    expect(Number(most)).toBeLessThan(Number(waits));
  });
});

describe('the log outside the database', () => {
  const { Changes, ChangesPolicy, ChangesRights } = changes.Resources;

  it('is private, kept after its stack, and costs no key', () => {
    expect(changes.Rules.OnlySydney.Assertions[0].Assert).toContain('ap-southeast-2');
    expect(ofType(changes, 'AWS::S3::Bucket')).toEqual([Changes]);
    expect(ofType(changes, 'AWS::KMS::Key')).toEqual([]);
    expect(Changes).toMatchObject({
      DeletionPolicy: 'RetainExceptOnCreate',
      UpdateReplacePolicy: 'Retain',
      Properties: { VersioningConfiguration: { Status: 'Enabled' } },
    });
    expect(new Set(Object.values(Changes.Properties.PublicAccessBlockConfiguration))).toEqual(
      new Set([true]),
    );
  });

  it('keeps each entry for 60 days, which is longer than any backup', () => {
    const [old, left] = Changes.Properties.LifecycleConfiguration.Rules;
    expect(old).toMatchObject({
      Status: 'Enabled',
      ExpirationInDays: 60,
      NoncurrentVersionExpiration: { NoncurrentDays: 1 },
    });
    expect(left).toMatchObject({ Status: 'Enabled', ExpiredObjectDeleteMarker: true });
  });

  it('can only be added to, by the server and by everybody else', () => {
    const [encrypted, once, ...others] = ChangesPolicy.Properties.PolicyDocument.Statement;
    expect(others).toEqual([]);
    expect(encrypted.Condition).toEqual({ Bool: { 'aws:SecureTransport': 'false' } });
    expect(once).toMatchObject({
      Effect: 'Deny',
      Principal: '*',
      Action: 's3:PutObject',
      Condition: { Null: { 's3:if-none-match': 'true' } },
    });
    const [add, nothingElse, ...more] = ChangesRights.Properties.PolicyDocument.Statement;
    expect(more).toEqual([]);
    expect(add).toMatchObject({
      Effect: 'Allow',
      Action: 's3:PutObject',
      Resource: 'Sub:${Changes.Arn}/*',
    });
    expect(nothingElse).toMatchObject({
      Effect: 'Deny',
      NotAction: 's3:PutObject',
      Resource: ['GetAtt:Changes.Arn', 'Sub:${Changes.Arn}/*'],
    });
    expect(nothingElse).not.toHaveProperty('Condition');
    const program = read('infra/server/bin/log-one');
    expect(program).toContain("--if-none-match '*'");
    expect(program.match(/aws s3api \S+/g)).toEqual(['aws s3api put-object']);
  });

  it('goes to the store that the server is told about', () => {
    const [script, values] = server.Resources.Server.Properties.UserData['Fn::Base64']['Fn::Sub'];
    expect(script).toContain('\nCHANGES_BUCKET=${ChangesBucket}\n');
    expect(values.ChangesBucket).toBe('ImportValue:filesacross-changes-bucket');
    expect(changes.Outputs.ChangesBucket.Export.Name).toBe('filesacross-changes-bucket');
    expect(changes.Outputs.ChangesRightsArn.Export.Name).toBe('filesacross-changes-rights');
  });

  it('is waited for by the server for longer than the program behind it may take', () => {
    const store = read('server/src/main/java/com/filesacross/server/aws/S3OutsideStore.java');
    const unit = read('infra/server/units/filesacross-log@.service');
    const [, most] = /RuntimeMaxSec=(\d+)/.exec(unit) ?? [];
    const [, waits] = /Duration\.ofSeconds\(\d+\), Duration\.ofSeconds\((\d+)\)/.exec(store) ?? [];
    expect(Number(most)).toBeLessThan(Number(waits));
    const [, atOnce] = /AT_ONCE = (\d+);/.exec(store) ?? [];
    const [, connections] =
      /MaxConnections=(\d+)/.exec(read('infra/server/units/filesacross-log.socket')) ?? [];
    expect(Number(connections)).toBe(Number(atOnce) + 1);
  });
});

describe('the store of incoming files', () => {
  const { Incoming, IncomingPolicy, Records, RecordsPolicy, RecordsKey, RecordsRights } =
    records.Resources;
  const { Locked, LockedPolicy } = records.Resources;
  const {
    ScannerRole,
    Scanner,
    ScanResultsRule,
    ScanResults,
    UnusedScanResults,
    ScanResultsPolicy,
  } = records.Resources;
  const rights = RecordsRights.Properties.PolicyDocument.Statement;

  it('is private, encrypted with its own key, and keeps nothing that was deleted', () => {
    expect(records.Rules.OnlySydney.Assertions[0].Assert).toContain('ap-southeast-2');
    expect(ofType(records, 'AWS::S3::Bucket')).toEqual([Incoming, Records, Locked]);
    for (const { Properties } of [Incoming, Records, Locked]) {
      // An older version would still be there after we said that a file was deleted.
      expect(Properties).not.toHaveProperty('VersioningConfiguration');
      expect(Object.values(Properties.PublicAccessBlockConfiguration)).toEqual([
        true,
        true,
        true,
        true,
      ]);
      const [encryption] = Properties.BucketEncryption.ServerSideEncryptionConfiguration;
      expect(encryption.ServerSideEncryptionByDefault).toEqual({
        SSEAlgorithm: 'aws:kms',
        KMSMasterKeyID: 'GetAtt:RecordsKey.Arn',
      });
    }
    for (const kept of [Incoming, Records, Locked, RecordsKey]) {
      expect(kept).toMatchObject({
        DeletionPolicy: 'RetainExceptOnCreate',
        UpdateReplacePolicy: 'Retain',
      });
    }
    for (const [policy, store] of [
      [IncomingPolicy, 'Incoming'],
      [RecordsPolicy, 'Records'],
      [LockedPolicy, 'Locked'],
    ]) {
      expect(policy.Properties.Bucket).toBe(`Ref:${store}`);
      const [encrypted, ...others] = policy.Properties.PolicyDocument.Statement;
      expect(others).toEqual([]);
      expect(encrypted).toMatchObject({
        Effect: 'Deny',
        Resource: [`GetAtt:${store}.Arn`, `Sub:\${${store}.Arn}/*`],
        Condition: { Bool: { 'aws:SecureTransport': 'false' } },
      });
    }
  });

  it('never deletes a received file by its age, and gives none to a browser', () => {
    expect(Records.Properties.LifecycleConfiguration.Rules).toEqual([
      {
        Id: 'RemoveUnfinishedUploads',
        Status: 'Enabled',
        AbortIncompleteMultipartUpload: { DaysAfterInitiation: 1 },
      },
    ]);
    expect(Records.Properties).not.toHaveProperty('CorsConfiguration');
  });

  it('keeps a blocked file where nobody can read it, and never longer than its longest time', () => {
    const [unfinished, forgotten, ...others] = Locked.Properties.LifecycleConfiguration.Rules;
    expect(others).toEqual([]);
    expect(unfinished).toMatchObject({
      Status: 'Enabled',
      AbortIncompleteMultipartUpload: { DaysAfterInitiation: 1 },
    });
    const [, longest] =
      /WRONG_PATIENT_KEPT\(\s*"record\.wrong-patient-kept",\s*Type\.DAYS,\s*\d+,\s*\d+,\s*(\d+),/.exec(
        read('core/src/main/java/com/filesacross/core/settings/Setting.java'),
      ) ?? [];
    expect(forgotten.Status).toBe('Enabled');
    expect(Number(longest)).toBeGreaterThan(0);
    expect(forgotten.ExpirationInDays).toBeGreaterThan(Number(longest));
    expect(Locked.Properties).not.toHaveProperty('CorsConfiguration');
    const about = rights.filter((/** @type {Loose} */ { Resource }) =>
      JSON.stringify(Resource).includes('Locked'),
    );
    expect(about).toEqual([
      {
        Sid: 'LockAndDeleteFiles',
        Effect: 'Allow',
        Action: ['s3:PutObject', 's3:DeleteObject'],
        Resource: 'Sub:${Locked.Arn}/*',
      },
      {
        Sid: 'NothingElseWithLockedFiles',
        Effect: 'Deny',
        NotAction: ['s3:PutObject', 's3:DeleteObject'],
        Resource: ['GetAtt:Locked.Arn', 'Sub:${Locked.Arn}/*'],
      },
    ]);
  });

  it('forgets what our own server forgot', () => {
    const [unfinished, forgotten, ...others] = Incoming.Properties.LifecycleConfiguration.Rules;
    expect(others).toEqual([]);
    expect(unfinished).toEqual({
      Id: 'RemoveUnfinishedUploads',
      Status: 'Enabled',
      AbortIncompleteMultipartUpload: { DaysAfterInitiation: 4 },
    });
    // Whoever goes on with an upload within the longest time that can be set still finds it.
    const [, kind, longest] =
      /UNSENT_UPLOAD\(\s*"upload\.unsent-kept", Type\.(\w+), \d+, \d+, (\d+),/.exec(
        read('core/src/main/java/com/filesacross/core/settings/Setting.java'),
      ) ?? [];
    expect(kind).toBe('HOURS');
    expect(unfinished.AbortIncompleteMultipartUpload.DaysAfterInitiation * 24).toBeGreaterThan(
      Number(longest),
    );
    expect(forgotten).toEqual({
      Id: 'RemoveWhatWasForgotten',
      Status: 'Enabled',
      ExpirationInDays: 14,
    });
  });

  it('takes parts from a browser only on our own pages', () => {
    expect(Incoming.Properties.CorsConfiguration.CorsRules).toEqual([
      {
        AllowedOrigins: ['Sub:https://${StaffHost}', 'Sub:https://${VisitorHost}'],
        AllowedMethods: ['PUT'],
        AllowedHeaders: ['x-amz-checksum-sha256'],
        MaxAge: 3000,
      },
    ]);
  });

  it('can be read by the server only to check a file, and its rules can never be changed', () => {
    const known = [
      's3:ListBucket',
      's3:ListBucketMultipartUploads',
      's3:PutObject',
      's3:ListMultipartUploadParts',
      's3:AbortMultipartUpload',
      's3:DeleteObject',
      's3:GetObject',
    ];
    /** @param {string} effect */
    const withEffect = (effect) =>
      rights.filter((/** @type {Loose} */ { Effect }) => Effect === effect);
    expect(
      withEffect('Allow').flatMap((/** @type {Loose} */ { Action }) => [Action].flat()),
    ).toEqual([
      ...known,
      's3:ListBucket',
      's3:PutObject',
      's3:DeleteObject',
      's3:GetObject',
      's3:PutObject',
      's3:DeleteObject',
      'sqs:ReceiveMessage',
      'sqs:DeleteMessage',
      'guardduty:SendObjectMalwareScan',
      'kms:Decrypt',
      'kms:GenerateDataKey',
    ]);
    expect(
      withEffect('Allow')
        .filter((/** @type {Loose} */ { Action }) => /GetObject|sqs|guardduty/.test(String(Action)))
        .map((/** @type {Loose} */ { Resource }) => Resource),
    ).toEqual(['Sub:${Incoming.Arn}/*', 'Sub:${Records.Arn}/*', 'GetAtt:ScanResults.Arn', '*']);
    const [refused, withoutAddress, tooOld, refusedThere, ofLocked, ...others] = withEffect('Deny');
    expect(others).toEqual([]);
    expect(ofLocked.Sid).toBe('NothingElseWithLockedFiles');
    // Exactly these rights on exactly this store.
    const named = (/** @type {string} */ wanted) =>
      rights.find((/** @type {Loose} */ { Sid }) => Sid === wanted);
    expect(named('FindReceivedFiles')).toEqual({
      Sid: 'FindReceivedFiles',
      Effect: 'Allow',
      Action: 's3:ListBucket',
      Resource: 'GetAtt:Records.Arn',
    });
    expect(named('KeepAndDeleteReceivedFiles')).toEqual({
      Sid: 'KeepAndDeleteReceivedFiles',
      Effect: 'Allow',
      Action: ['s3:PutObject', 's3:DeleteObject'],
      Resource: 'Sub:${Records.Arn}/*',
    });
    expect(named('GiveOutReceivedFiles')).toEqual({
      Sid: 'GiveOutReceivedFiles',
      Effect: 'Allow',
      Action: 's3:GetObject',
      Resource: 'Sub:${Records.Arn}/*',
    });
    // And only through an address that was signed less than a minute ago.
    expect([withoutAddress, tooOld]).toEqual([
      {
        Sid: 'NoReceivedFileWithoutAnAddress',
        Effect: 'Deny',
        Action: 's3:GetObject',
        Resource: 'Sub:${Records.Arn}/*',
        Condition: { StringNotEquals: { 's3:authType': 'REST-QUERY-STRING' } },
      },
      {
        Sid: 'NoAddressAfterAMinute',
        Effect: 'Deny',
        Action: 's3:GetObject',
        Resource: 'Sub:${Records.Arn}/*',
        Condition: { NumericGreaterThan: { 's3:signatureAge': 60_000 } },
      },
    ]);
    // Nothing else with what was received: no other version, no tags, no rules of the store.
    expect(refusedThere).toEqual({
      Sid: 'NothingElseWithReceivedFiles',
      Effect: 'Deny',
      NotAction: ['s3:ListBucket', 's3:PutObject', 's3:DeleteObject', 's3:GetObject'],
      Resource: ['GetAtt:Records.Arn', 'Sub:${Records.Arn}/*'],
    });
    expect(refused).toEqual({
      Sid: 'NothingElse',
      Effect: 'Deny',
      NotAction: known,
      Resource: ['GetAtt:Incoming.Arn', 'Sub:${Incoming.Arn}/*'],
    });
  });

  it('has a scanner that can read this store and nothing else, and marks no file', () => {
    expect(Scanner.Properties).toEqual({
      Role: 'GetAtt:ScannerRole.Arn',
      ProtectedResource: { S3Bucket: { BucketName: 'Ref:Incoming' } },
      Actions: { Tagging: { Status: 'DISABLED' } },
    });
    // Only the scanner itself can have this role.
    expect(ScannerRole.Properties.AssumeRolePolicyDocument.Statement).toEqual([
      {
        Effect: 'Allow',
        Principal: { Service: 'malware-protection-plan.guardduty.amazonaws.com' },
        Action: 'sts:AssumeRole',
      },
    ]);
    expect(Object.keys(ScannerRole.Properties).sort()).toEqual([
      'AssumeRolePolicyDocument',
      'Policies',
    ]);
    const [{ PolicyDocument }, ...others] = ScannerRole.Properties.Policies;
    expect(others).toEqual([]);
    const rule =
      'Sub:arn:${AWS::Partition}:events:${AWS::Region}:${AWS::AccountId}:rule/DO-NOT-DELETE-AmazonGuardDutyMalwareProtectionS3*';
    expect(
      PolicyDocument.Statement.map((/** @type {Loose} */ { Action, Resource }) => [
        [Action].flat().join(' '),
        Resource,
      ]),
    ).toEqual([
      ['events:PutRule events:DeleteRule events:PutTargets events:RemoveTargets', rule],
      ['events:DescribeRule events:ListTargetsByRule', rule],
      ['s3:GetObject s3:GetObjectVersion', 'Sub:${Incoming.Arn}/*'],
      ['s3:PutBucketNotification s3:GetBucketNotification s3:ListBucket', 'GetAtt:Incoming.Arn'],
      ['s3:PutObject', 'Sub:${Incoming.Arn}/malware-protection-resource-validation-object'],
      ['kms:Decrypt kms:GenerateDataKey', 'GetAtt:RecordsKey.Arn'],
    ]);
  });

  it('gives each result of the scanner to a queue that nobody else can write to', () => {
    const { EventPattern, Targets } = ScanResultsRule.Properties;
    expect(EventPattern).toEqual({
      source: ['aws.guardduty'],
      'detail-type': ['GuardDuty Malware Protection Object Scan Result'],
      detail: { s3ObjectDetails: { bucketName: ['Ref:Incoming'] } },
    });
    expect(Targets).toEqual([{ Id: 'results', Arn: 'GetAtt:ScanResults.Arn' }]);
    for (const queue of [ScanResults, UnusedScanResults]) {
      expect(queue.Properties.SqsManagedSseEnabled).toBe(true);
    }
    expect(ScanResults.Properties.RedrivePolicy.deadLetterTargetArn).toBe(
      'GetAtt:UnusedScanResults.Arn',
    );
    const [write, encrypted, ...others] = ScanResultsPolicy.Properties.PolicyDocument.Statement;
    expect(others).toEqual([]);
    expect(write).toMatchObject({
      Effect: 'Allow',
      Action: 'sqs:SendMessage',
      Condition: { ArnEquals: { 'aws:SourceArn': 'GetAtt:ScanResultsRule.Arn' } },
    });
    expect(encrypted).toMatchObject({
      Effect: 'Deny',
      Condition: { Bool: { 'aws:SecureTransport': 'false' } },
    });
  });

  it('is needed by the stack of the server only when it is chosen', () => {
    expect(server.Parameters.Uploads).toMatchObject({
      AllowedValues: ['none', 'closed', 'open'],
      Default: 'none',
    });
    expect(server.Conditions.HasIncomingStore).toEqual([['Ref:Uploads', 'none']]);
    expect(server.Conditions.UploadsOpen).toEqual(['Ref:Uploads', 'open']);
    const [script, values] = server.Resources.Server.Properties.UserData['Fn::Base64']['Fn::Sub'];
    expect(script).toContain('\nUPLOADS=${UploadStore}\nINCOMING_ADDRESS=${IncomingAddress}\n');
    expect(script).toContain('\nRECORDS_ADDRESS=${RecordsAddress}\n');
    expect(values.RecordsAddress).toEqual([
      'HasIncomingStore',
      'ImportValue:filesacross-records-received-address',
      '',
    ]);
    expect(records.Outputs.RecordsAddress.Export.Name).toBe('filesacross-records-received-address');
    expect(script).toContain('\nLOCKED_ADDRESS=${LockedAddress}\n');
    expect(values.LockedAddress).toEqual([
      'HasIncomingStore',
      'ImportValue:filesacross-records-locked-address',
      '',
    ]);
    expect(records.Outputs.LockedAddress.Export.Name).toBe('filesacross-records-locked-address');
    expect(script).toContain('\nSCAN_RESULTS=${ScanResults}\n');
    expect(values.ScanResults).toEqual([
      'HasIncomingStore',
      'ImportValue:filesacross-records-scan-results',
      '',
    ]);
    expect(records.Outputs.ScanResults.Export.Name).toBe('filesacross-records-scan-results');
    expect(values.UploadStore).toEqual(['UploadsOpen', 'aws-s3', '']);
    expect(values.IncomingAddress).toEqual([
      'HasIncomingStore',
      'ImportValue:filesacross-records-address',
      '',
    ]);
    expect(records.Outputs.IncomingAddress.Export.Name).toBe('filesacross-records-address');
    expect(records.Outputs.RecordsRightsArn.Export.Name).toBe('filesacross-records-rights');
    expect(read('infra/server/bin/run-java')).toContain(
      '\nexport FILESACROSS_UPLOADS="${UPLOADS:-}"\n',
    );
  });

  it('opens no public page, whatever the settings of the server say', () => {
    const lines = read('infra/server/bin/run-java').split('\n');
    expect(lines.filter((line) => line.includes('PUBLIC_PAGES'))).toEqual([
      'export FILESACROSS_PUBLIC_PAGES=',
    ]);
  });

  it('offers no form on paper, whatever the settings of the server say', () => {
    const lines = read('infra/server/bin/run-java').split('\n');
    expect(lines.filter((line) => line.includes('PAPER_FORM'))).toEqual([
      'export FILESACROSS_PAPER_FORM_ENABLED=',
    ]);
  });

  it('needs an address with encryption before practices can send files', () => {
    const start = (/** @type {Record<string, string>} */ settings, what = 'server') =>
      spawnSync('/bin/bash', ['infra/server/bin/run-java', what], {
        encoding: 'utf8',
        // No other program is found, so whatever goes on ends here, too.
        env: { PATH: '/nowhere', ...settings },
      });
    const says = "FAILED: UPLOADS is set, but INCOMING_ADDRESS doesn't begin with https://\n";
    const UPLOADS = 'aws-s3';
    const good = 'https://invented-incoming.s3.ap-southeast-2.amazonaws.com';
    for (const INCOMING_ADDRESS of ['', 'http://invented.example', 'https://', ` ${good}`]) {
      expect(start({ UPLOADS, INCOMING_ADDRESS })).toMatchObject({ status: 1, stdout: says });
    }
    expect(start({ UPLOADS })).toMatchObject({ status: 1, stdout: says });
    // Nor without the store where received files go.
    const there = 'https://invented-records.s3.ap-southeast-2.amazonaws.com';
    for (const more of [
      {},
      { RECORDS_ADDRESS: '' },
      { RECORDS_ADDRESS: 'http://invented.example' },
    ]) {
      expect(start({ UPLOADS, INCOMING_ADDRESS: good, ...more })).toMatchObject({
        status: 1,
        stdout:
          "FAILED: UPLOADS is set, but RECORDS_ADDRESS doesn't begin with https://, so no file could be released\n",
      });
    }
    // Nor without the store where blocked files go.
    const locked = 'https://invented-locked.s3.ap-southeast-2.amazonaws.com';
    const both = { INCOMING_ADDRESS: good, RECORDS_ADDRESS: there };
    for (const more of [{}, { LOCKED_ADDRESS: '' }]) {
      const { status, stdout } = start({ ...both, ...more });
      expect(status).toBe(1);
      expect(stdout).toContain("LOCKED_ADDRESS isn't, so no file could be blocked or deleted");
    }
    expect(start({ UPLOADS, ...both, LOCKED_ADDRESS: 'http://invented.example' })).toMatchObject({
      status: 1,
      stdout:
        "FAILED: UPLOADS is set, but LOCKED_ADDRESS doesn't begin with https://, so no file could be blocked\n",
    });
    // Nor without the place where the results of the virus scanner are.
    for (const more of [{}, { SCAN_RESULTS: '' }]) {
      expect(start({ UPLOADS, ...both, LOCKED_ADDRESS: locked, ...more })).toMatchObject({
        status: 1,
        stdout:
          "FAILED: UPLOADS is set, but SCAN_RESULTS isn't, so no file would ever pass its virus scan\n",
      });
    }
    // Nor without that store while it knows the first one: then it couldn't delete anything, and nobody would hear
    // of it for a day.
    for (const more of [{}, { RECORDS_ADDRESS: '' }, { UPLOADS: '' }]) {
      expect(start({ INCOMING_ADDRESS: good, ...more })).toMatchObject({
        status: 1,
        stdout:
          'FAILED: INCOMING_ADDRESS is set, but RECORDS_ADDRESS isn\'t, so no file could be deleted or released. See "Before practices send files" in infra/README.md\n',
      });
    }
    // Without uploads it starts with any address, and nothing else asks for one.
    for (const [settings, what] of /** @type {[Record<string, string>, string][]} */ ([
      [
        {
          UPLOADS,
          INCOMING_ADDRESS: good,
          RECORDS_ADDRESS: there,
          LOCKED_ADDRESS: locked,
          SCAN_RESULTS: 'https://invented.example/1/q',
        },
        'server',
      ],
      [
        {
          UPLOADS: '',
          INCOMING_ADDRESS: 'http://127.0.0.1:4566/invented',
          RECORDS_ADDRESS: 'http://127.0.0.1:4566/invented-records',
          LOCKED_ADDRESS: 'http://127.0.0.1:4566/invented-locked',
        },
        'server',
      ],
      [{}, 'server'],
      [{ UPLOADS }, 'dispose'],
    ])) {
      const { stdout, stderr } = start(settings, what);
      expect(stdout).not.toContain('UPLOADS');
      expect(stderr).not.toBe('');
    }
  });

  it('is waited for by the server for longer than the program behind it may take', () => {
    const store = read('server/src/main/java/com/filesacross/server/aws/S3UploadStore.java');
    const unit = read('infra/server/units/filesacross-uploads@.service');
    const [, most] = /RuntimeMaxSec=(\d+)/.exec(unit) ?? [];
    const [, waits] = /LONGEST_ANSWER = Duration\.ofSeconds\((\d+)\)/.exec(store) ?? [];
    expect(Number(most)).toBeLessThan(Number(waits));
    // The program ends by itself before, so that it can still say why.
    const [, alarm] = /signal\.alarm\((\d{2})\)/.exec(read('infra/server/bin/upload-one')) ?? [];
    expect(Number(alarm)).toBeLessThan(Number(most));
    const [, atOnce] = /AT_ONCE = (\d+);/.exec(store) ?? [];
    const [, connections] =
      /MaxConnections=(\d+)/.exec(read('infra/server/units/filesacross-uploads.socket')) ?? [];
    expect(Number(connections)).toBe(Number(atOnce) + 1);
    // Before the server is ended by force, its jobs end one after the other.
    const [, place] = /LONGEST_WAIT = Duration\.ofSeconds\((\d+)\)/.exec(store) ?? [];
    const [, more] =
      /LONGEST_STOP = S3UploadStore\.LONGEST_QUESTION\.plusSeconds\((\d+)\)/.exec(
        read('server/src/main/java/com/filesacross/server/files/RemovalSchedule.java'),
      ) ?? [];
    const [, emails] =
      /LONGEST_STOP = Duration\.ofSeconds\((\d+)\)/.exec(
        read('server/src/main/java/com/filesacross/server/email/Schedule.java'),
      ) ?? [];
    const [, stops] =
      /TimeoutStopSec=(\d+)/.exec(read('infra/server/units/filesacross.service')) ?? [];
    const scanner = read('server/src/main/java/com/filesacross/server/aws/ScanHelper.java');
    const [, scanWaits] = /LONGEST_ANSWER = Duration\.ofSeconds\((\d+)\)/.exec(scanner) ?? [];
    const [, scanPlace] = /LONGEST_WAIT = Duration\.ofSeconds\((\d+)\)/.exec(scanner) ?? [];
    const checks = read('server/src/main/java/com/filesacross/server/files/CheckSchedule.java');
    const [, scanMore] =
      /LONGEST_STOP = ScanHelper\.LONGEST_QUESTION\.plusSeconds\((\d+)\)/.exec(checks) ?? [];
    const [, words] = /LAST_WORDS = Duration\.ofSeconds\((\d+)\)/.exec(checks) ?? [];
    const [, deliveries] =
      /LONGEST_STOP = Duration\.ofSeconds\((\d+)\)/.exec(
        read('server/src/main/java/com/filesacross/server/files/DeliverySchedule.java'),
      ) ?? [];
    const [, releases] =
      /LONGEST_STOP = Duration\.ofSeconds\((\d+)\)/.exec(
        read('server/src/main/java/com/filesacross/server/files/ReleaseSchedule.java'),
      ) ?? [];
    const [, blocked] =
      /LONGEST_STOP = Duration\.ofSeconds\((\d+)\)/.exec(
        read('server/src/main/java/com/filesacross/server/files/BlockedSchedule.java'),
      ) ?? [];
    const jobs = [
      ...[emails, place, waits, more, scanWaits, scanPlace, scanMore, words, deliveries],
      ...[releases, blocked],
    ]
      .map(Number)
      .reduce((sum, one) => sum + one);
    expect(jobs).toBeGreaterThan(Number(waits));
    expect(Number(stops)).toBeGreaterThan(jobs);
  });

  it('has a program of its own for received files, which also ends before the server gives up', () => {
    const store = read('server/src/main/java/com/filesacross/server/aws/S3RecordStore.java');
    const unit = read('infra/server/units/filesacross-records@.service');
    const program = read('infra/server/bin/record-one');
    const socket = read('infra/server/units/filesacross-records.socket');
    const most = Number((/RuntimeMaxSec=(\d+)/.exec(unit) ?? [])[1]);
    const waits = Number((/LONGEST_ANSWER = Duration\.ofSeconds\((\d+)\)/.exec(store) ?? [])[1]);
    const alarm = Number((/LONGEST = (\d+)/.exec(program) ?? [])[1]);
    expect(alarm).toBeGreaterThan(0);
    expect(most).toBeGreaterThan(alarm);
    expect(waits).toBeGreaterThan(most);
    // One copy, one that is blocked, one removal, and one that is just ending.
    expect(store.match(/new HelperSocket\(socket, "[^"]+", 1,/g)).toHaveLength(3);
    expect(Number((/MaxConnections=(\d+)/.exec(socket) ?? [])[1])).toBe(4);
    // A copy that goes on after the end of the server would keep the place.
    expect(read('infra/server/units/filesacross.service')).toMatch(
      /^ExecStopPost=.*systemctl stop .*filesacross-records@\*\.service/m,
    );
    expect(unit).toContain('\nDynamicUser=yes\n');
    expect(unit).not.toMatch(/^(ReadWritePaths|SupplementaryGroups|User)=/m);
  });

  it('gives out addresses through a program of its own, so that no copy holds up a download', () => {
    const store = read('server/src/main/java/com/filesacross/server/aws/S3RecordStore.java');
    const unit = read('infra/server/units/filesacross-downloads@.service');
    const program = read('infra/server/bin/download-one');
    const socket = read('infra/server/units/filesacross-downloads.socket');
    const most = Number((/RuntimeMaxSec=(\d+)/.exec(unit) ?? [])[1]);
    const waits = Number((/LONGEST_LINK = Duration\.ofSeconds\((\d+)\)/.exec(store) ?? [])[1]);
    const alarm = Number((/^LONGEST = (\d+)/m.exec(program) ?? [])[1]);
    expect(alarm).toBeGreaterThan(0);
    expect(most).toBeGreaterThan(alarm);
    expect(waits).toBeGreaterThan(most);
    const atOnce = Number((/LINKS_AT_ONCE = (\d+)/.exec(store) ?? [])[1]);
    expect(Number((/MaxConnections=(\d+)/.exec(socket) ?? [])[1])).toBe(atOnce + 1);
    expect(socket).toContain('\nSocketUser=filesacross\nSocketMode=0600\n');
    expect(program).toMatch(/^SECONDS = 60$/m);
    expect(unit).toContain('\nDynamicUser=yes\n');
    expect(unit).not.toMatch(/^(ReadWritePaths|SupplementaryGroups|User)=/m);
  });

  it('reads scans of paper forms through a program of its own, which ends before the server gives up', () => {
    const store = read('server/src/main/java/com/filesacross/server/aws/S3ScanStore.java');
    const unit = read('infra/server/units/filesacross-papers@.service');
    const program = read('infra/server/bin/paper-one');
    const socket = read('infra/server/units/filesacross-papers.socket');
    const most = Number((/RuntimeMaxSec=(\d+)/.exec(unit) ?? [])[1]);
    const waits = Number((/LONGEST_COPY = Duration\.ofSeconds\((\d+)\)/.exec(store) ?? [])[1]);
    const alarm = Number((/^LONGEST = (\d+)/m.exec(program) ?? [])[1]);
    expect(alarm).toBeGreaterThan(0);
    // The time for what goes out to a browser grows with the scan, on both sides alike.
    const speed = Number((/^BYTES_A_SECOND = ([\d_]+)/m.exec(program) ?? [])[1]?.replace('_', ''));
    expect(store).toContain('BYTES_A_SECOND = 100_000;');
    expect(speed).toBe(100_000);
    const longest = Math.floor((30 * 1024 * 1024) / speed);
    expect(program).toMatch(/^MOST = 30 \* 1024 \* 1024$/m);
    expect(most).toBeGreaterThan(alarm + longest);
    expect(waits + longest).toBeGreaterThan(most);
    // Both apps, and the proxy on the way, wait longer than that.
    const staff = read('staff-app/src/api/paperForms.ts');
    const visitor = read('secure-app/src/api/sentRequest.ts');
    for (const app of [staff, visitor]) {
      const gives = Number((/WHOLE_SCAN = (\d+) \* 60_000;/.exec(app) ?? [])[1]) * 60;
      expect(gives).toBeGreaterThan(waits + longest + 20);
    }
    const proxy = Number((/^\t\t\twrite (\d+)m$/m.exec(read('infra/caddy/Caddyfile')) ?? [])[1]);
    expect(proxy * 60).toBeGreaterThan(waits + longest + 20);
    // Those that go out, one that is compared or kept, and one that is just ending.
    const atOnce = Number((/AT_ONCE = (\d+)/.exec(store) ?? [])[1]);
    expect(Number((/MaxConnections=(\d+)/.exec(socket) ?? [])[1])).toBe(atOnce + 2);
    expect(socket).toContain('\nSocketUser=filesacross\nSocketMode=0600\n');
    expect(read('infra/server/units/filesacross.service')).toMatch(
      /^ExecStopPost=.*systemctl stop .*filesacross-papers@\*\.service/m,
    );
    expect(unit).toContain('\nMemoryMax=40M\n');
    expect(unit).toContain('\nDynamicUser=yes\n');
    expect(unit).not.toMatch(/^(ReadWritePaths|SupplementaryGroups|User|RuntimeDirectory)=/m);
  });
});

describe('the check of incoming files', () => {
  /** @param {string} name */
  const unit = (name) => read(`infra/server/units/filesacross-${name}@.service`);
  /** @param {string} text @param {RegExp} form */
  const number = (text, form) => Number((form.exec(text) ?? [])[1]?.replaceAll('_', ''));
  const helper = read('server/src/main/java/com/filesacross/server/aws/CheckHelper.java');

  it('has no network, no setting, no key and a user of its own', () => {
    const lines = unit('check').split('\n');
    expect(lines).toEqual(
      expect.arrayContaining([
        'User=filesacross-check',
        'PrivateNetwork=yes',
        'IPAddressDeny=any',
        'MemoryMax=256M',
        'MemorySwapMax=0',
        'LimitCORE=0',
        'StandardError=null',
        'ReadWritePaths=/var/lib/filesacross-check',
        'TemporaryFileSystem=/run:ro',
      ]),
    );
    expect(unit('check')).not.toMatch(/^Environment/m);
  });

  it('leaves nothing on the disk, however it ends', () => {
    const empties = '/var/lib/filesacross-check -mindepth 1 -delete';
    for (const one of [
      unit('check'),
      unit('fetch'),
      read('infra/server/units/filesacross.service'),
    ]) {
      expect(one).toMatch(new RegExp(`^ExecStopPost=.*${empties}`, 'm'));
    }
    expect(read('infra/server/etc/tmpfiles.conf')).toContain(
      '\nD /var/lib/filesacross-check 2770 filesacross-check filesacross-check\n',
    );
    // Nor does an earlier check, also one that doesn't end by itself.
    expect(unit('fetch')).toContain(
      '\nExecStartPre=+/usr/bin/systemctl --quiet stop filesacross-check@*.service\n',
    );
    // Another file is fetched only when that is done.
    for (const name of ['fetch', 'check']) {
      expect(read(`infra/server/units/filesacross-${name}.socket`)).toContain(
        '\nMaxConnections=1\n',
      );
    }
  });

  it('is waited for by the server for longer than each program may take', () => {
    const fetches = number(unit('fetch'), /RuntimeMaxSec=(\d+)/);
    expect(number(read('infra/server/bin/fetch-one'), /LONGEST = (\d+)/)).toBeLessThan(fetches);
    expect(fetches).toBeLessThan(number(helper, /LONGEST_FETCH = Duration\.ofSeconds\((\d+)\)/));
    const [, longest] =
      /CHECK_TIME\(\s*"upload\.check-time", Type\.MINUTES, \d+, \d+, (\d+),/.exec(
        read('core/src/main/java/com/filesacross/core/settings/Setting.java'),
      ) ?? [];
    const checks = number(unit('check'), /RuntimeMaxSec=(\d+)/);
    expect(Number(longest) * 60).toBeLessThan(checks);
    expect(checks).toBeLessThan(number(helper, /LONGEST_CHECK = Duration\.ofSeconds\((\d+)\)/));
    const scans = read('server/src/main/java/com/filesacross/server/aws/ScanHelper.java');
    expect(number(unit('scans'), /RuntimeMaxSec=(\d+)/)).toBeLessThan(
      number(scans, /LONGEST_ANSWER = Duration\.ofSeconds\((\d+)\)/),
    );
    expect(
      number(read('infra/server/units/filesacross-scans.socket'), /MaxConnections=(\d+)/),
    ).toBe(number(scans, /AT_ONCE = (\d+);/) + 1);
  });

  it('can write the largest file that can be uploaded, and what can come out of one', () => {
    const settings = read('core/src/main/java/com/filesacross/core/settings/Setting.java');
    /** @param {string} name */
    const highest = (name) =>
      number(
        settings,
        new RegExp(`${name}\\([^)]*?Type\\.MEGABYTES,\\s*\\d+,\\s*\\d+,\\s*([\\d_]+),`),
      );
    expect(highest('UPLOAD_SIZE')).toBeLessThan(number(unit('fetch'), /LimitFSIZE=(\d+)M/));
    expect(highest('UNPACKED_SIZE')).toBeLessThanOrEqual(
      number(unit('check'), /LimitFSIZE=(\d+)G/) * 1024,
    );
  });

  // Otherwise the program takes the question for a wrong one, and no file is looked into any more.
  it('is asked for no more than its program allows', () => {
    const settings = read('core/src/main/java/com/filesacross/core/settings/Setting.java');
    const program = read(
      'transfers/src/main/java/com/filesacross/transfers/filecheck/CheckProgram.java',
    );
    for (const [setting, most] of [
      ['UNPACKED_FILES', 'MOST_FILES'],
      ['UNPACKED_LEVELS', 'MOST_LEVELS'],
      ['SEARCHED_PAGES', 'MOST_PAGES'],
      ['SEARCHED_LETTERS', 'MOST_LETTERS'],
    ]) {
      const highest = new RegExp(
        `${setting}\\([^)]*?Type\\.COUNT,\\s*[\\d_]+,\\s*[\\d_]+,\\s*([\\d_]+),`,
      );
      expect(number(settings, highest), setting).toBeLessThanOrEqual(
        number(program, new RegExp(`${most} = ([\\d_]+);`)),
      );
    }
  });
});

describe('the emails', () => {
  const { Domain, Sending, SendingEvents, Reports, ReportsPolicy, EmailRights } = email.Resources;
  const { ReportsRule, ReturnedRule, ComplaintRule } = email.Resources;

  it('come from our domain, and nothing records who opens them', () => {
    expect(email.Rules.OnlySydney.Assertions[0].Assert).toContain('ap-southeast-2');
    expect(Domain.Properties.EmailIdentity).toBe('filesacross.com');
    expect(SendingEvents.Properties.EventDestination.MatchingEventTypes).toEqual([
      'bounce',
      'complaint',
      'reject',
      'deliveryDelay',
      'delivery',
    ]);
  });

  it('use the settings of SES that the server names', () => {
    const [, named] =
      /--configuration-set-name (\S+)/.exec(read('infra/server/bin/email-one')) ?? [];
    expect(named).toBe('filesacross');
    expect(Sending.Properties.Name).toBe(named);
    expect(SendingEvents.Properties.ConfigurationSetName).toBe('Ref:Sending');
  });

  it('are reported, except automatic answers and those of others', () => {
    expect(ofType(email, 'AWS::Events::Rule')).toEqual([ReportsRule, ReturnedRule, ComplaintRule]);
    const mail = { tags: { 'ses:configuration-set': ['Ref:Sending'] } };
    expect(ReportsRule.Properties.EventPattern).toEqual({
      source: ['aws.ses'],
      detail: { mail, eventType: ['Reject', 'DeliveryDelay', 'Delivery'] },
    });
    expect(ReturnedRule.Properties.EventPattern).toEqual({
      source: ['aws.ses'],
      detail: {
        mail,
        eventType: ['Bounce'],
        bounce: { bounceSubType: [{ 'anything-but': ['AutoReply'] }] },
      },
    });
    // Neither one that was taken out of the spam.
    expect(ComplaintRule.Properties.EventPattern).toEqual({
      source: ['aws.ses'],
      detail: {
        mail,
        eventType: ['Complaint'],
        complaint: {
          complaintFeedbackType: [{ exists: false }, { 'anything-but': ['not-spam'] }],
        },
      },
    });
  });

  it('are never held back by the list that Amazon keeps', () => {
    expect(Sending.Properties.SuppressionOptions).toEqual({ SuppressedReasons: [] });
  });

  it('leave no address or text in the queue', () => {
    const all = [ReportsRule, ReturnedRule, ComplaintRule].map(({ Properties }) => {
      const [target, ...others] = Properties.Targets;
      expect(others).toEqual([]);
      return target.InputTransformer;
    });
    const map = { kind: '$.detail.eventType', message: '$.detail.mail.messageId' };
    expect(all).toEqual([
      { InputPathsMap: map, InputTemplate: '"<kind> <message>"' },
      {
        InputPathsMap: {
          ...map,
          type: '$.detail.bounce.bounceType',
          reason: '$.detail.bounce.bounceSubType',
        },
        InputTemplate: '"<kind>/<type>/<reason> <message>"',
      },
      {
        InputPathsMap: { ...map, type: '$.detail.complaint.complaintSubType' },
        InputTemplate: '"<kind>/<type> <message>"',
      },
    ]);
    expect(Reports.Properties.SqsManagedSseEnabled).toBe(true);
  });

  it('are reported only by our own rules', () => {
    const allowed = ReportsPolicy.Properties.PolicyDocument.Statement.filter(
      (/** @type {Loose} */ { Effect }) => Effect === 'Allow',
    );
    expect(allowed).toEqual([
      expect.objectContaining({
        Principal: { Service: 'events.amazonaws.com' },
        Action: 'sqs:SendMessage',
        Condition: {
          ArnEquals: {
            'aws:SourceArn': [
              'GetAtt:ReportsRule.Arn',
              'GetAtt:ReturnedRule.Arn',
              'GetAtt:ComplaintRule.Arn',
            ],
          },
        },
      }),
    ]);
  });

  it('can be sent by the server from our domain only', () => {
    expect(EmailRights.Properties.Roles).toEqual(['ImportValue:filesacross-server-role']);
    expect(server.Outputs.ServerRoleName).toMatchObject({
      Value: 'Ref:ServerRole',
      Export: { Name: 'filesacross-server-role' },
    });
    const [send, read, ...others] = EmailRights.Properties.PolicyDocument.Statement;
    expect(others).toEqual([]);
    expect(send).toMatchObject({
      Action: 'ses:SendEmail',
      Resource: [
        expect.stringMatching(/:identity\/\$\{Domain\}$/),
        expect.stringMatching(/:configuration-set\/\$\{Sending\}$/),
      ],
      Condition: { StringLike: { 'ses:FromAddress': '*@filesacross.com' } },
    });
    expect(read).toMatchObject({
      Action: ['sqs:ReceiveMessage', 'sqs:DeleteMessage'],
      Resource: 'GetAtt:Reports.Arn',
    });
  });

  it('come from an address that the server accepts too', () => {
    const [, ours] =
      /OURS =\s*Pattern\.compile\("(.*)"\)/.exec(
        read('core/src/main/java/com/filesacross/core/email/SendingAddress.java'),
      ) ?? [];
    expect(server.Parameters.SendingAddress.AllowedPattern).toBe(ours?.replaceAll('\\\\', '\\'));
    // Another stack that used it would stop every change of it.
    expect(server.Outputs).not.toHaveProperty('SendingAddress');
  });

  it('have the same queue on the server', () => {
    const [script] = server.Resources.Server.Properties.UserData['Fn::Base64']['Fn::Sub'];
    expect(script).toContain('\nSENDING_ADDRESS=${SendingAddress}\n');
    expect(script).toContain(`/\${AWS::AccountId}/${Reports.Properties.QueueName}\n`);
  });
});

describe('the files for AWS', () => {
  it('have no default for an account, address, email or amount', () => {
    for (const { Parameters = {} } of [
      ...[budget, backup, evidence, changes, records, server, release, email],
    ]) {
      const withDefault = Object.keys(Parameters).filter((name) => 'Default' in Parameters[name]);
      expect([
        'CreateServer',
        'InstanceType',
        'DataDiskSize',
        'ExistingDataDisk',
        'CreateLogs',
        'LinkKeyVersion',
        'Uploads',
      ]).toEqual(expect.arrayContaining(withDefault));
    }
  });

  it('hold no account number, access key or ID of something that exists', () => {
    const files = readdirSync('infra', { recursive: true, withFileTypes: true })
      .filter((file) => file.isFile())
      .map((file) => `${file.parentPath}/${file.name}`)
      .concat('.github/workflows/release.yml');
    for (const file of files) {
      // A checksum also has long numbers, but between letters.
      expect(read(file), file).not.toMatch(
        /(?<![\da-f.])\d{12}(?![\da-f])|AKIA[A-Z\d]{16}|\b(i|vol|ami|vpc|sg|eipalloc)-[\da-f]{8,}/,
      );
    }
  });

  it('start with a spending alert that needs nothing else', () => {
    expect(ofType(budget, 'AWS::Budgets::Budget')).toHaveLength(1);
    expect(Object.keys(budget.Resources)).toHaveLength(1);
    expect(JSON.stringify(budget)).not.toContain('ImportValue');
  });
});

describe('the access of GitHub', () => {
  const role = release.Resources.ReleaseRole.Properties;

  it('is only for one repository and its protected environment', () => {
    const [trust, ...others] = role.AssumeRolePolicyDocument.Statement;
    expect(others).toEqual([]);
    expect(trust.Condition).toEqual({
      StringEquals: {
        'token.actions.githubusercontent.com:aud': 'sts.amazonaws.com',
        'token.actions.githubusercontent.com:sub': 'Ref:GitHubSubject',
      },
    });
    const subject = new RegExp(`^(?:${release.Parameters.GitHubSubject.AllowedPattern})$`);
    expect('repo:owner@1/name@2:environment:production').toMatch(subject);
    for (const other of [
      'repo:owner/*:environment:production',
      'repo:owner/name:ref:refs/heads/main',
      'repo:owner/name:environment:production-2',
      '*',
    ]) {
      expect(other).not.toMatch(subject);
    }
  });

  it('allows one command, and adding or comparing a package', () => {
    const allowed = role.Policies[0].PolicyDocument.Statement.filter(
      (/** @type {Loose} */ { Effect }) => Effect === 'Allow',
    );
    expect(allowed.flatMap((/** @type {Loose} */ { Action }) => Action)).toEqual([
      's3:PutObject',
      's3:GetObject',
      'ssm:SendCommand',
      'ssm:SendCommand',
      'ssm:ListCommandInvocations',
    ]);
    const commands = allowed.filter(
      (/** @type {Loose} */ { Action }) => Action === 'ssm:SendCommand',
    );
    expect(commands[0].Resource).toMatch(/:document\/\$\{InstallRelease\}$/);
    expect(commands[1].Condition.StringEquals).toEqual({
      'ssm:resourceTag/filesacross-release-target': 'production',
    });
  });

  it('checks the version and the checksum before the command sees it', () => {
    const { parameters, mainSteps } = release.Resources.InstallRelease.Properties.Content;
    const version = new RegExp(parameters.version.allowedPattern);
    const commit = '0123456789abcdef0123456789abcdef01234567';
    expect(`1.0.0-${commit}`).toMatch(version);
    for (const bad of [
      '',
      '1.0.0',
      `1.0.0-${commit};id`,
      `1.0.0 ${commit}`,
      `../1.0.0-${commit}`,
    ]) {
      expect(bad).not.toMatch(version);
    }
    const sum = new RegExp(parameters.sha256.allowedPattern);
    expect('a'.repeat(64)).toMatch(sum);
    for (const bad of ['', 'a'.repeat(63), `${'a'.repeat(64)};id`, 'A'.repeat(64)]) {
      expect(bad).not.toMatch(sum);
    }
    expect(mainSteps).toHaveLength(1);
    expect(mainSteps[0].inputs.runCommand).toEqual([
      "/usr/local/sbin/filesacross-release '{{ version }}' '{{ sha256 }}'",
    ]);
  });
});

describe('the release workflow', () => {
  /** @type {Loose} */
  const workflow = parse(read('.github/workflows/release.yml'));
  /** @type {Loose} */
  const checks = parse(read('.github/workflows/checks.yml'));

  /**
   * The job itself and all jobs that must succeed before it.
   *
   * @param {string} name
   * @returns {string[]}
   */
  const before = (name) =>
    [workflow.jobs[name].needs ?? []]
      .flat()
      .flatMap((/** @type {string} */ job) => [job, ...before(job)]);

  it('starts only by hand', () => {
    expect(Object.keys(workflow.on)).toEqual(['workflow_dispatch']);
  });

  it('reaches AWS in one job only, after the checks and in the protected environment', () => {
    /** @type {[string, Loose][]} */
    const jobs = Object.entries(workflow.jobs);
    const withAws = jobs.filter(
      ([, job]) =>
        job.permissions?.['id-token'] !== undefined ||
        /aws|secrets\./i.test(JSON.stringify([job.steps ?? [], job.env ?? {}, job.secrets ?? {}])),
    );
    expect(withAws.map(([name]) => name)).toEqual(['release']);
    expect(workflow.permissions).toEqual({ contents: 'read' });
    expect(workflow.jobs.release.environment).toBe('production');
    expect(before('release')).toEqual(expect.arrayContaining(['approval-is-required', 'checks']));
    expect(before('tag')).toContain('release');
  });

  it('never goes on after a failure', () => {
    for (const job of /** @type {Loose[]} */ (Object.values(workflow.jobs))) {
      expect(job).not.toHaveProperty('if');
      expect(job).not.toHaveProperty('continue-on-error');
      for (const step of job.steps ?? []) {
        expect(step).not.toHaveProperty('if');
        expect(step).not.toHaveProperty('continue-on-error');
      }
    }
  });

  it('marks the version before its database changes can run', () => {
    const names = workflow.jobs.release.steps.map((/** @type {Loose} */ { name }) => name);
    const mark = names.indexOf('Mark the version whose database changes may run');
    expect(mark).toBeGreaterThan(-1);
    expect(mark).toBeLessThan(names.indexOf('Install it on the server'));
  });

  describe('waits for the server', () => {
    const { run } = workflow.jobs.release.steps.find(
      (/** @type {Loose} */ { name }) => name === 'Install it on the server',
    );

    /**
     * Runs the step with an "aws" that gives these answers, one for each question.
     *
     * @param {string[]} answers "error" is a question that fails
     */
    function install(...answers) {
      const folder = mkdtempSync(join(tmpdir(), 'filesacross-install-'));
      try {
        const aws = `#!/bin/bash
          echo "$*" >>"$FOLDER/calls"
          [ "$2" = send-command ] && { echo command-1; exit 0; }
          answer=$(head -n 1 "$FOLDER/answers")
          sed 1d "$FOLDER/answers" >"$FOLDER/rest" && mv "$FOLDER/rest" "$FOLDER/answers"
          [ "$answer" != error ] || exit 255
          echo "$answer"\n`;
        writeFileSync(join(folder, 'aws'), aws, { mode: 0o755 });
        writeFileSync(join(folder, 'sleep'), '#!/bin/bash\n', { mode: 0o755 });
        // Fewer tries, so that the test is quick.
        writeFileSync(join(folder, 'seq'), '#!/bin/bash\necho 1 2 3 4 5 6 7 8\n', { mode: 0o755 });
        writeFileSync(join(folder, 'answers'), answers.join('\n') + '\n');
        const { status } = spawnSync('bash', ['-e', '-c', run], {
          env: {
            PATH: `${folder}:${process.env.PATH ?? ''}`,
            FOLDER: folder,
            VERSION: 'v',
            SHA256: 's',
          },
        });
        const left = readFileSync(join(folder, 'answers'), 'utf8').trim();
        return { status, left, calls: readFileSync(join(folder, 'calls'), 'utf8') };
      } finally {
        rmSync(folder, { recursive: true, force: true });
      }
    }

    it('also when a question fails or nothing is known yet', () => {
      const { status, calls } = install('', 'error', 'Pending', 'error', 'InProgress', 'Success');
      expect(status).toBe(0);
      expect(calls).toContain('--timeout-seconds 120');
      expect(calls).toContain('version=v,sha256=s');
    });

    it.each(['Failed', 'TimedOut', 'Cancelled'])('and stops at "%s"', (answer) => {
      expect(install('InProgress', answer, 'Success')).toMatchObject({
        status: 1,
        left: 'Success',
      });
    });

    it('but not forever', () => {
      expect(install('InProgress').status).toBe(1);
    });
  });

  it('runs the same checks as a pull request, and all of them', () => {
    expect(workflow.jobs.checks.uses).toBe('./.github/workflows/checks.yml');
    expect(Object.keys(checks.on)).toContain('workflow_call');
    const [, all = ''] = /^ALL="([^"]+)"$/m.exec(read('check.sh')) ?? [];
    const started = /** @type {Loose[]} */ (Object.values(checks.jobs))
      .flatMap(({ steps }) => steps ?? [])
      .flatMap(({ run }) => /^\.\/check\.sh (.+)$/.exec(run ?? '')?.[1]?.split(' ') ?? []);
    // The security workflow runs these two by itself.
    expect([...started, 'secrets', 'libraries'].sort()).toEqual(all.split(' ').sort());
  });
});
