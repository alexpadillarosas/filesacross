import { describe, expect, it } from 'vitest';
import { approvalProblems } from './check-approval.mjs';

/** Shaped like GitHub's answers. The person is invented. */
const GOOD = {
  name: 'production',
  can_admins_bypass: false,
  protection_rules: [
    { type: 'required_reviewers', reviewers: [{ type: 'User', reviewer: { login: 'invented' } }] },
    { type: 'branch_policy' },
  ],
  deployment_branch_policy: { protected_branches: false, custom_branch_policies: true },
};
const MAIN = { branch_policies: [{ name: 'main', type: 'branch' }] };

describe('the approval of a release', () => {
  it('is there when a person must approve, only for main, and nobody can skip it', () => {
    expect(approvalProblems(GOOD, MAIN)).toEqual([]);
  });

  it.each([
    ['nobody', []],
    ['an empty list', [{ type: 'required_reviewers', reviewers: [] }]],
    ['only a waiting time', [{ type: 'wait_timer' }]],
  ])('needs a reviewer, not %s', (_, protection_rules) => {
    expect(approvalProblems({ ...GOOD, protection_rules }, MAIN)).toEqual([
      expect.stringContaining('required reviewer'),
    ]);
  });

  it.each([true, undefined])('must hold for administrators too (%s)', (can_admins_bypass) => {
    // JSON leaves out what is undefined, as an older answer of GitHub would.
    const answer = JSON.stringify({ ...GOOD, can_admins_bypass });
    expect(approvalProblems(JSON.parse(answer), MAIN)).toEqual([
      expect.stringContaining('Administrators'),
    ]);
  });

  it.each([
    ['every branch', null, MAIN],
    ['all protected branches', { protected_branches: true, custom_branch_policies: false }, MAIN],
    ['no list', GOOD.deployment_branch_policy, {}],
    ['a pattern', GOOD.deployment_branch_policy, { branch_policies: [{ name: 'main*' }] }],
    [
      'a tag called main',
      GOOD.deployment_branch_policy,
      { branch_policies: [{ name: 'main', type: 'tag' }] },
    ],
    [
      'another branch too',
      GOOD.deployment_branch_policy,
      { branch_policies: [{ name: 'main' }, { name: 'other' }] },
    ],
  ])('may only be for main, not for %s', (_, deployment_branch_policy, branches) => {
    expect(approvalProblems({ ...GOOD, deployment_branch_policy }, branches)).toEqual([
      expect.stringContaining('branch main'),
    ]);
  });

  it('is missing when GitHub answers something else', () => {
    expect(approvalProblems({}, {})).toHaveLength(3);
  });
});
