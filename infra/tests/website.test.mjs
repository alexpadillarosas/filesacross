/** The website's stack, and the forwarding of the old domain. Nothing here reaches AWS or Cloudflare. */
import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { WEBSITE_HEADERS } from '../../config/page-headers.ts';
import { readFirstPages, readPages } from '../../config/website.ts';
import { template } from './template.mjs';

const { Resources: website, Rules: rules } = template('website');
const guide = readFileSync('infra/README.md', 'utf8');

/**
 * @typedef {{ type: string, name: string, content: string, proxied?: boolean, priority?: number }} DnsRecord
 * @type {{
 *   zone: string,
 *   records: DnsRecord[],
 *   rule: {
 *     expression: string,
 *     action: string,
 *     action_parameters: {
 *       from_value: {
 *         target_url: { value: string }, status_code: number, preserve_query_string: boolean
 *       }
 *     }
 *   }
 * }}
 */
const old = JSON.parse(readFileSync('infra/old-domain.json', 'utf8'));

describe('the website', () => {
  it('sends the headers that the tests in the browsers use', () => {
    const { SecurityHeadersConfig: security, CustomHeadersConfig: custom } =
      website.Headers.Properties.ResponseHeadersPolicyConfig;
    expect({
      'Content-Security-Policy': security.ContentSecurityPolicy.ContentSecurityPolicy,
      'Cross-Origin-Opener-Policy': custom.Items[0].Value,
      'Permissions-Policy': custom.Items[1].Value,
      'Referrer-Policy': security.ReferrerPolicy.ReferrerPolicy,
      'Strict-Transport-Security': `max-age=${String(security.StrictTransportSecurity.AccessControlMaxAgeSec)}`,
      'X-Content-Type-Options': 'nosniff',
      'X-Frame-Options': security.FrameOptions.FrameOption,
    }).toEqual(WEBSITE_HEADERS);
    expect(custom.Items.map((/** @type {{ Header: string }} */ { Header }) => Header)).toEqual([
      'Cross-Origin-Opener-Policy',
      'Permissions-Policy',
    ]);
    expect(security.ContentTypeOptions).toEqual({ Override: true });
    const { DefaultCacheBehavior: behaviour } = website.Website.Properties.DistributionConfig;
    expect(behaviour.ResponseHeadersPolicyId).toBe('Ref:Headers');
    expect(behaviour.ViewerProtocolPolicy).toBe('redirect-to-https');
  });

  it('is apart from the server, and only CloudFront can read its files', () => {
    expect(JSON.stringify(website)).not.toMatch(/ImportValue|EC2|\.filesacross\.com/);
    expect(website.Website.Properties.DistributionConfig.Origins).toHaveLength(1);
    expect(Object.values(website.Pages.Properties.PublicAccessBlockConfiguration)).toEqual([
      true,
      true,
      true,
      true,
    ]);
    const [allowed, ...others] = website.PagesPolicy.Properties.PolicyDocument.Statement.filter(
      (/** @type {{ Effect: string }} */ { Effect }) => Effect === 'Allow',
    );
    expect(others).toEqual([]);
    expect(allowed).toMatchObject({
      Principal: { Service: 'cloudfront.amazonaws.com' },
      Action: 's3:GetObject',
    });
    expect(allowed.Condition.StringEquals['aws:SourceArn']).toContain('${Website}');
  });

  it('shows pages that both websites have', () => {
    const { DefaultRootObject: start, CustomErrorResponses: errors } =
      website.Website.Properties.DistributionConfig;
    expect(start).toBe('index.html');
    expect(errors).toEqual([
      expect.objectContaining({
        ErrorCode: 403,
        ResponseCode: 404,
        ResponsePagePath: '/not-found.html',
      }),
    ]);
    for (const name of [start, 'not-found.html']) {
      expect(readPages()).toContain(name);
      expect(readFirstPages()).toContain(`first/${name}`);
    }
  });

  it('is uploaded by a role that reaches only its own store', () => {
    const {
      MaxSessionDuration: seconds,
      Policies: policies,
      ...others
    } = website.Uploader.Properties;
    expect(seconds).toBe(3600);
    expect(Object.keys(others)).toEqual(['AssumeRolePolicyDocument']);
    expect(
      policies[0].PolicyDocument.Statement.map(
        (/** @type {{ Effect: string, Action: string, Resource: string }} */ one) => [
          one.Effect,
          one.Action,
          one.Resource,
        ],
      ),
    ).toEqual([
      ['Allow', 's3:ListBucket', 'GetAtt:Pages.Arn'],
      ['Allow', ['s3:PutObject', 's3:DeleteObject'], 'Sub:${Pages.Arn}/*'],
    ]);
    expect(policies).toHaveLength(1);
  });

  it('keeps no log of its visitors', () => {
    expect(website.Website.Properties.DistributionConfig).not.toHaveProperty('Logging');
  });

  it('is where CloudFront accepts a certificate', () => {
    expect(rules.OnlyVirginia.Assertions[0].Assert).toContain('us-east-1');
  });
});

/**
 * What Cloudflare does with an address by these records and this rule. Its rules see only requests
 * for names with a proxied record, and "true" is every one of them.
 *
 * @param {string} address
 */
function forward(address) {
  const { hostname } = new URL(address);
  const name =
    hostname === old.zone
      ? '@'
      : hostname.endsWith(`.${old.zone}`)
        ? hostname.slice(0, -old.zone.length - 1)
        : undefined;
  const arrives = old.records.some((one) => one.name === name && one.proxied);
  const { target_url: target, status_code: status } = old.rule.action_parameters.from_value;
  return arrives && old.rule.expression === 'true' && old.rule.action === 'redirect'
    ? { status, location: target.value }
    : undefined;
}

describe('the old domain', () => {
  it.each([
    'http://docsharevault.com',
    'https://docsharevault.com/',
    'https://www.docsharevault.com',
    'http://www.docsharevault.com/some/page?reference=7KQ-4TX#there',
    'https://docsharevault.com//other.example/',
  ])('sends %s to the new one, without what follows', (address) => {
    expect(forward(address)).toEqual({ status: 301, location: 'https://filesacross.com' });
    expect(old.rule.action_parameters.from_value.preserve_query_string).toBe(false);
  });

  it('has no other names, and no website of its own', () => {
    expect(forward('https://app.docsharevault.com/')).toBeUndefined();
    const names = old.records.filter(({ type }) => /^(A|AAAA|CNAME)$/.test(type));
    expect(names.map(({ name, content }) => [name, content])).toEqual([
      ['@', '100::'],
      ['www', '100::'],
    ]);
  });

  it('says that it sends and accepts no email', () => {
    const mail = old.records.filter(({ type }) => /^(MX|TXT)$/.test(type));
    expect(mail.map(({ name, content }) => [name, content])).toEqual([
      ['@', '.'],
      ['@', 'v=spf1 -all'],
      ['_dmarc', expect.stringMatching(/^v=DMARC1; p=reject; sp=reject;/)],
      ['*._domainkey', 'v=DKIM1; p='],
    ]);
  });

  it('is described in the guide with exactly these values', () => {
    const step = guide.slice(guide.indexOf('### 11.'), guide.indexOf('## What a release does'));
    const rows = step
      .split('\n')
      .filter((line) => line.startsWith('| '))
      .map((line) => line.split('|').map((cell) => cell.trim()));
    const records = rows
      .filter(([, type = '']) => /^(A|AAAA|CNAME|MX|TXT)$/.test(type))
      .map(([, type, name, content, also = '']) => ({
        type,
        name: name?.replaceAll('`', ''),
        content: content?.replaceAll('`', ''),
        ...(also.includes('**Proxied**') ? { proxied: true } : {}),
        ...(/Priority \d+/.test(also)
          ? { priority: Number(/Priority (\d+)/.exec(also)?.[1]) }
          : {}),
      }));
    expect(records).toEqual(old.records);

    const setting = (/** @type {string} */ name) => rows.find(([, one]) => one === name)?.[2];
    const { target_url: target, status_code: status } = old.rule.action_parameters.from_value;
    expect(old.rule.expression).toBe('true');
    expect(setting('When')).toBe('**All incoming requests**');
    expect(setting('URL')).toBe(`\`${target.value}\``);
    expect(setting('Status code')).toBe(`**${String(status)}**`);
    expect(old.rule.action_parameters.from_value.preserve_query_string).toBe(false);
    expect(setting('Preserve query string')).toBe('Off');
  });
});
