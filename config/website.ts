/**
 * Puts the pages of the public website together, and says what still stands in the way of publishing
 * them: every claim must be true of the running product (Story 6.7).
 */
import { createHash } from 'node:crypto';
import { existsSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { basename, join, resolve } from 'node:path';
import { JSDOM } from 'jsdom';
import type { Plugin } from 'vite';
import { parse } from 'yaml';

export const WEBSITE = join(import.meta.dirname, '../website');
const LIST = 'website/claims.json';

/** The wording of these needs the founder's yes. */
export const LEGAL_PAGES = ['privacy.html', 'terms.html'];
/** The simple first page, a website of its own (D-43). */
const FIRST = 'first';

/** A promise that no story makes true: only the founder can keep it. */
export const PROMISE = 'founder';
/** Its last step is the publishing itself, so it can't be done before. */
const THIS_STORY = '6-7';
/** Requests for records go out from here on, and the first page says that none do. */
const SENDING = '3-3';

/** For each page, the words of each text and the stories that make them true. */
export type Claims = Record<string, Record<string, string[]>>;

const pagesIn = (folder: string) =>
  readdirSync(join(WEBSITE, folder))
    .filter((file) => file.endsWith('.html'))
    .sort();
export const readPages = () => pagesIn('.');
export const readFirstPages = () => pagesIn(FIRST).map((file) => `${FIRST}/${file}`);

const read = (file: string) => readFileSync(join(WEBSITE, file), 'utf8');
export const readClaims = () => JSON.parse(read('claims.json')) as Claims;

/** Puts the shared parts into a page. Parts can't hold parts. */
export function withParts(html: string, page: string): string {
  const whole = html.replace(/<!-- part:([\w-]+) -->/g, (_, part: string) =>
    read(`parts/${part}.html`),
  );
  return whole.replace(/<nav[\s\S]*?<\/nav>/, (nav) =>
    nav.replace(`href="/${page}"`, `href="/${page}" aria-current="page"`),
  );
}

const TEXTS = 'title, label, button, a';
/** The last one is what the script of the Reference box says. */
const SPOKEN = ['aria-label', 'alt', 'placeholder', 'title', 'data-empty'];

/** Every text of a page that a person can read or hear, each once. */
export function wordsOf(html: string): string[] {
  const { document } = new JSDOM(html).window;
  const found = new Set<string>();
  const add = (text: string | null) => {
    const words = text?.replace(/\s+/g, ' ').trim();
    if (words) {
      found.add(words);
    }
  };
  const walker = document.createTreeWalker(document, 4 /* texts */);
  while (walker.nextNode()) {
    const { parentElement: around, textContent } = walker.currentNode;
    if (textContent?.trim() && around && !around.closest('script, style')) {
      // The words around a link belong to its sentence.
      const text = around.closest('p, h1, h2, h3, li') ?? around.closest(TEXTS);
      add(text?.textContent ?? textContent);
    }
  }
  for (const element of document.querySelectorAll('*')) {
    SPOKEN.forEach((name) => {
      add(element.getAttribute(name));
    });
    if (element.matches('meta[name=description]')) {
      add(element.getAttribute('content'));
    }
  }
  return [...found];
}

/**
 * What the founder accepts: the whole source of the page with its shared parts, so also its links,
 * its title and its date. Only line breaks and spaces don't count. The values aren't in it yet.
 */
export const fingerprintOf = (html: string, page: string) =>
  createHash('sha256').update(withParts(html, page).replace(/\s+/g, ' ').trim()).digest('hex');

const EVERY = 'every page';
const isFirst = (page: string) => page.startsWith(`${FIRST}/`);
/** The part of the list that belongs to one of the two websites. */
const claimsOf = (claims: Claims, first: boolean): Claims =>
  Object.fromEntries(Object.entries(claims).filter(([page]) => isFirst(page) === first));

/** The list and the pages of one website have exactly the same words. */
export function compareClaims(all: Claims, first = false): string[] {
  const claims = claimsOf(all, first);
  const shared = Object.keys(claims[EVERY] ?? {});
  const pages = first ? readFirstPages() : readPages();
  const words = new Map(pages.map((page) => [page, wordsOf(withParts(read(page), page))]));
  const unknown = pages.flatMap((page) => {
    const listed = [...shared, ...Object.keys(claims[page] ?? {})];
    return (words.get(page) ?? [])
      .filter((one) => !listed.includes(one))
      .map((one) => `${page}: not in ${LIST}: "${one}"`);
  });
  const gone = Object.entries(claims).flatMap(([page, texts]) =>
    Object.keys(texts)
      .filter((one) =>
        page === EVERY
          ? !pages.every((name) => words.get(name)?.includes(one))
          : !words.get(page)?.includes(one),
      )
      .map((one) => `${page}: only in ${LIST}: "${one}"`),
  );
  return [...unknown, ...gone];
}

const findStory = (statuses: Record<string, string>, story: string) =>
  Object.entries(statuses).find(([key]) => key.startsWith(`${story}-`)) ?? [];

/** The claims whose story isn't done, by story. */
export function compareStories(claims: Claims, statuses: Record<string, string>): string[] {
  const texts = Object.values(claimsOf(claims, false)).flatMap((page) => Object.entries(page));
  const stories = [...new Set(texts.flatMap(([, needs]) => needs))].filter(
    (story) => story !== PROMISE,
  );
  return stories.sort().flatMap((story) => {
    const [name, status] = findStory(statuses, story);
    if (status === 'done' || (story === THIS_STORY && status === 'review')) {
      return [];
    }
    const count = texts.filter(([, needs]) => needs.includes(story)).length;
    return [
      `Story ${name ?? story} is ${status ?? 'unknown'}, and ${count} of the texts need${count === 1 ? 's' : ''} it`,
    ];
  });
}

export interface Values {
  legalName: string;
  contact: string;
  /** How long finished requests are kept, such as "7 years". No story fixes it (Story 6.16). */
  requestPeriod: string;
  /** How long emails to the contact address are kept. */
  emailPeriod: string;
}

/** All come from outside the repository, which is public. */
export const readValues = (environment: Record<string, string | undefined>): Values => ({
  legalName: environment.FILESACROSS_LEGAL_NAME?.trim() ?? '',
  contact: environment.FILESACROSS_CONTACT_EMAIL?.trim() ?? '',
  requestPeriod: environment.FILESACROSS_REQUEST_PERIOD?.trim() ?? '',
  emailPeriod: environment.FILESACROSS_EMAIL_PERIOD?.trim() ?? '',
});

const PRETEND = /[[\]{}<>]|\b(example|invented|test|todo|legal business name)\b/i;

const checkContact = ({ contact }: Values) =>
  /^[\w.+-]+@([\w-]+\.)+[a-z]{2,}$/i.test(contact) &&
  !/[@.](example|invalid|invented|localhost|test|(your)?domain)(\.[\w.]+)?$/i.test(contact)
    ? []
    : ['FILESACROSS_CONTACT_EMAIL is missing, or is no real email address'];

const checkLegalName = ({ legalName }: Values) =>
  /\p{L}{2}/u.test(legalName) && !PRETEND.test(legalName)
    ? []
    : ['FILESACROSS_LEGAL_NAME is missing, or is no real legal business name'];

const checkPeriods = ({ requestPeriod, emailPeriod }: Values) =>
  Object.entries({
    FILESACROSS_REQUEST_PERIOD: requestPeriod,
    FILESACROSS_EMAIL_PERIOD: emailPeriod,
  })
    .filter(
      ([, period]) => !/^([2-9]|[1-9]\d+) (days|months|years)$|^1 (day|month|year)$/.test(period),
    )
    .map(([name]) => `${name} is missing, or is no period such as "7 years"`);

/** Accepted is a fingerprint, so a later change of the wording needs a new yes. */
export const checkAccepted = (accepted: Record<string, string | null>) =>
  LEGAL_PAGES.flatMap((page) => {
    const wording = fingerprintOf(read(page), page);
    return accepted[page] === wording
      ? []
      : [`${page} isn't accepted. Who accepts it writes this in website/accepted.json: ${wording}`];
  });

/** Only the founder's computer has the private folder with the status of each story. */
function readStatuses(environment: Record<string, string | undefined>) {
  const file =
    environment.FILESACROSS_SPRINT_STATUS ??
    join(WEBSITE, '../_bmad-output/implementation-artifacts/sprint-status.yaml');
  if (!existsSync(file)) {
    return undefined;
  }
  const content = parse(readFileSync(file, 'utf8')) as {
    development_status?: Record<string, string> | null;
  } | null;
  return content?.development_status ?? undefined;
}
const NO_STATUSES =
  'The status of the stories is missing: set FILESACROSS_SPRINT_STATUS to its file';

/** Tests bring a file of their own, so that they don't depend on what the founder accepted. */
const readAccepted = ({ FILESACROSS_ACCEPTED: file }: Record<string, string | undefined>) =>
  JSON.parse(file ? readFileSync(file, 'utf8') : read('accepted.json')) as Record<
    string,
    string | null
  >;

/** The simple first page needs only the address, and is true only until requests are sent. */
export function firstPageProblems(environment: Record<string, string | undefined>): string[] {
  const statuses = readStatuses(environment);
  const [name, status] = findStory(statuses ?? {}, SENDING);
  return [
    ...checkContact(readValues(environment)),
    ...compareClaims(readClaims(), true),
    ...(statuses ? [] : [NO_STATUSES]),
    ...(statuses && !status ? [`Story ${SENDING} is unknown`] : []),
    ...(name && status === 'done'
      ? [`Story ${name} is done, so the first page isn't true any more: publish the five pages`]
      : []),
  ];
}

/** Everything that stands in the way of publishing the five pages. */
export function problemsOf(environment: Record<string, string | undefined>): string[] {
  const values = readValues(environment);
  const claims = readClaims();
  const statuses = readStatuses(environment);
  return [
    ...checkLegalName(values),
    ...checkContact(values),
    ...checkPeriods(values),
    ...checkAccepted(readAccepted(environment)),
    ...compareClaims(claims),
    ...(statuses ? compareStories(claims, statuses) : [NO_STATUSES]),
  ];
}

const DRAFT =
  '<p class="draft">This is a draft. Nobody has accepted its wording yet, so it doesn\'t count.</p>';

const escape = (text: string) =>
  text.replace(/[&<>"']/g, (sign) => `&#${String(sign.charCodeAt(0))};`);

/** Without values, the page shows the places where they go. */
export function fill(html: string, values: Values, isPublished: boolean): string {
  const { legalName, contact, requestPeriod, emailPeriod } = values;
  const address = escape(contact);
  return html
    .replaceAll('{{legal name}}', () => escape(legalName) || '[legal business name]')
    .replaceAll('{{contact}}', () =>
      address ? `<a href="mailto:${address}">${address}</a>` : '[contact address]',
    )
    .replaceAll('{{request period}}', () => escape(requestPeriod) || '[set period]')
    .replaceAll('{{email period}}', () => escape(emailPeriod) || '[set period]')
    .replaceAll('<!-- draft -->', isPublished ? '' : DRAFT);
}

/** Empties the folder of an earlier build. Never one that holds anything else. */
function emptyFolder(folder: string) {
  const files = existsSync(folder) ? readdirSync(folder) : [];
  const others = files.filter((file) => !/^(assets|\.DS_Store|[\w-]+\.html)$/.test(file));
  if (others.length > 0) {
    throw new Error(`${folder} holds files that no build made, such as ${others[0] ?? ''}`);
  }
  files.forEach((file) => {
    rmSync(join(folder, file), { recursive: true });
  });
}

export interface Kind {
  isFirst: boolean;
  isPublished: boolean;
}

/** Puts the pages together. A build for publishing stops while something isn't true or is missing. */
export function websitePages(kind: Kind, environment: Record<string, string | undefined>): Plugin {
  return {
    name: 'filesacross-website',
    configResolved({ root, build, command, logger }) {
      const folder = kind.isFirst ? join(WEBSITE, FIRST) : WEBSITE;
      if (resolve(root) !== folder) {
        throw new Error(`This mode builds ${folder}, not ${root}. See "scripts" in package.json`);
      }
      if (!kind.isPublished || command !== 'build') {
        return;
      }
      // Also before a refusal, so that nobody uploads what an earlier build left there.
      emptyFolder(resolve(root, build.outDir));
      for (const name of ['FILESACROSS_SPRINT_STATUS', 'FILESACROSS_ACCEPTED']) {
        if (environment[name]) {
          logger.warn(`Not the usual file: ${name} is ${environment[name]}`);
        }
      }
      const problems = kind.isFirst ? firstPageProblems(environment) : problemsOf(environment);
      if (problems.length > 0) {
        throw new Error(['The website is not ready to be published:', ...problems].join('\n- '));
      }
    },
    transformIndexHtml: {
      order: 'pre',
      handler: (html, { filename }) =>
        fill(withParts(html, basename(filename)), readValues(environment), kind.isPublished),
    },
  };
}
