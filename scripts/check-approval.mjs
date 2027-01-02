/**
 * A release needs a person's approval, may only come from main, and nobody can skip that (Q-36).
 * Reads GitHub's own answers about the environment "production". Used by release.yml:
 *   node scripts/check-approval.mjs <environment.json> <branches.json>
 */
import { readFileSync } from 'node:fs';
import { pathToFileURL } from 'node:url';

/**
 * @typedef {{
 *   can_admins_bypass?: boolean,
 *   protection_rules?: { type: string, reviewers?: unknown[] }[],
 *   deployment_branch_policy?: { custom_branch_policies?: boolean } | null,
 * }} Environment
 * @typedef {{ branch_policies?: { name: string, type?: string }[] }} Branches
 */

/**
 * @param {Environment} environment the answer of /environments/production
 * @param {Branches} branches the answer of /environments/production/deployment-branch-policies
 */
export function approvalProblems(environment, branches) {
  const problems = [];
  const reviewers = (environment.protection_rules ?? [])
    .filter(({ type }) => type === 'required_reviewers')
    .flatMap((rule) => rule.reviewers ?? []);
  if (reviewers.length === 0) {
    problems.push('The environment production needs a required reviewer.');
  }
  if (environment.can_admins_bypass !== false) {
    problems.push('Administrators can skip the protection of the environment production.');
  }
  const allowed = branches.branch_policies ?? [];
  if (
    environment.deployment_branch_policy?.custom_branch_policies !== true ||
    allowed.length !== 1 ||
    allowed[0]?.name !== 'main' ||
    (allowed[0].type ?? 'branch') !== 'branch'
  ) {
    problems.push('The environment production must allow the branch main and nothing else.');
  }
  return problems;
}

if (import.meta.url === pathToFileURL(process.argv[1] ?? '').href) {
  const [environment, branches] = process.argv
    .slice(2)
    .map((file) => /** @type {unknown} */ (JSON.parse(readFileSync(file, 'utf8'))));
  const problems = approvalProblems(
    /** @type {Environment} */ (environment ?? {}),
    /** @type {Branches} */ (branches ?? {}),
  );
  if (problems.length > 0) {
    console.error(problems.join('\n'));
    process.exit(1);
  }
  console.log('A person must approve this release');
}
