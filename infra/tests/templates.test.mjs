/** What the CloudFormation files and the release workflow promise, read from the files themselves. */
import { spawnSync } from 'node:child_process';
import { mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { parse } from 'yaml';

/** @typedef {any} Loose the content of a YAML file */

const read = (/** @type {string} */ file) => readFileSync(file, 'utf8');

/**
 * CloudFormation's short forms, such as !Ref, become the text of their value.
 *
 * @param {string} name
 * @returns {Loose}
 */
function template(name) {
  const tags = ['Ref', 'Sub', 'GetAtt', 'ImportValue'].map((short) => ({
    tag: `!${short}`,
    resolve: (/** @type {string} */ value) => `${short}:${value}`,
  }));
  const lists = ['Equals', 'If'].map((short) => ({
    tag: `!${short}`,
    collection: /** @type {const} */ ('seq'),
    resolve: (/** @type {Loose} */ value) => value,
  }));
  return parse(read(`infra/${name}.yaml`), { customTags: [...tags, ...lists] });
}

/**
 * @param {Loose} content
 * @param {string} type
 * @returns {Loose[]}
 */
const ofType = (content, type) =>
  Object.values(content.Resources).filter((/** @type {Loose} */ { Type }) => Type === type);

const budget = template('budget');
const server = template('server');
const release = template('github-release');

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

  it('may read only its own two passwords', () => {
    const statements = server.Resources.ServerRole.Properties.Policies[0].PolicyDocument.Statement;
    const reading = statements.filter((/** @type {Loose} */ { Action }) =>
      [Action].flat().some((action) => /^ssm:(Get|\*)|^\*/.test(action)),
    );
    expect(reading).toHaveLength(1);
    expect(reading[0].Resource).toEqual([
      expect.stringMatching(/:parameter\/filesacross\/production\/db-password$/),
      expect.stringMatching(/:parameter\/filesacross\/production\/migration-db-password$/),
    ]);
    expect(server.Resources.ServerRole.Properties).not.toHaveProperty('ManagedPolicyArns');
  });

  it('has the same Caddy as the tests', () => {
    const [, tested] = /caddy:([\d.]+)@/.exec(read('infra/tests/compose.yaml')) ?? [];
    expect(read('infra/server/packages.sh')).toContain(`\nCADDY_VERSION=${tested ?? '?'}\n`);
  });
});

describe('the files for AWS', () => {
  it('have no default for an account, address, email or amount', () => {
    for (const { Parameters } of [budget, server, release]) {
      const withDefault = Object.keys(Parameters).filter((name) => 'Default' in Parameters[name]);
      expect([
        'CreateServer',
        'InstanceType',
        'DataDiskSize',
        'ExistingDataDisk',
        'CreateLogs',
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
