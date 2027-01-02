/** The AD-1 diagram for the apps, and the folders inside them (Q-20, Q-22). */

const ANY = '(^|/)';
const APP = `${ANY}(staff-app|secure-app)/src/`;

/** What the pages with lists of Requests, and everything beside the Map, may use of "api". */
const ASKED_AROUND_REQUESTS = {
  'Requests.tsx': [],
  'RequestPanel.tsx': ['openRequests'],
  'IslandPanel.tsx': ['openRequests', 'oldPracticeCalls'],
  'RequestMapPage.tsx': ['openRequests', 'practices'],
  'useMapPanel.ts': [],
  'features/map/': ['openRequests'],
};

/** @type {import('dependency-cruiser').IConfiguration} */
export default {
  forbidden: [
    {
      name: 'an-app-knows-no-other-module',
      comment: 'Apps use only their own files, ui-tokens and libraries.',
      severity: 'error',
      from: { path: `${ANY}(staff-app|secure-app|website)/src/` },
      to: {
        path: `${ANY}(staff-app|secure-app|website|server|core|transfers|infra)/`,
        pathNot: [`${ANY}$2/src/`, 'node_modules'],
      },
    },
    {
      name: 'ui-tokens-knows-nothing',
      severity: 'error',
      from: { path: `${ANY}ui-tokens/src/`, pathNot: '\\.test\\.ts$' },
      to: { pathNot: `${ANY}ui-tokens/src/` },
    },
    {
      name: 'common-folders-know-no-feature',
      severity: 'error',
      from: { path: `${APP}(shared|layout|api|i18n)/` },
      to: { path: `${APP}features/` },
    },
    {
      name: 'a-feature-knows-no-other-feature',
      severity: 'error',
      from: { path: `${APP}features/([^/]+)/` },
      to: { path: `${APP}features/`, pathNot: `${ANY}$2/src/features/$3/` },
    },
    {
      name: 'what-to-do-with-a-request-is-in-its-shared-part',
      comment:
        'An action belongs in OpenedParts of OpenedRequest.tsx. So the page of a Request and the Map offer the same. Prepare.tsx has the form.',
      severity: 'error',
      from: {
        path: `${ANY}staff-app/src/`,
        pathNot: `${ANY}staff-app/src/(features/requests/|(OpenedRequest|Prepare)\\.tsx$|.*\\.test\\.tsx?$)`,
      },
      to: {
        path: `${ANY}staff-app/src/features/requests/`,
        // The lists and the search, how a status is called, what is kept in the memory of the page, and
        // the paper to print, which is a page of its own. The link to it is in the shared part.
        pathNot: `/(${[
          ...['RequestList', 'FoundRequests', 'SearchFields', 'useSearch', 'useStatusText'],
          ...['withoutNames', 'keptNote', 'keptPlace', 'keptSearch', 'PaperPrint'],
        ].join('|')})\\.tsx?$`,
      },
    },
    ...Object.entries(ASKED_AROUND_REQUESTS).map(([file, asked]) => ({
      name: `only-the-shared-part-asks-about-a-request-${file
        .replace(/\W+$|\.tsx?$/, '')
        .replace(/\W+/g, '-')
        .toLowerCase()}`,
      comment: 'What is asked about one Request belongs in OpenedRequest.tsx or below it.',
      severity: /** @type {const} */ ('error'),
      from: { path: `${ANY}staff-app/src/${file}`, pathNot: '\\.test\\.tsx?$' },
      to: {
        path: `${ANY}staff-app/src/api/`,
        ...(asked.length > 0 && { pathNot: `/(${asked.join('|')})\\.ts$` }),
      },
    })),
    {
      name: 'only-api-uses-the-generated-types',
      severity: 'error',
      from: { path: APP, pathNot: `${APP}api/` },
      to: { path: `${APP}api/generated/` },
    },
    {
      name: 'only-api-calls-the-server',
      severity: 'error',
      from: { path: APP, pathNot: `${APP}api/` },
      to: { path: 'openapi-fetch' },
    },
    {
      name: 'primereact-only-in-staff-app',
      severity: 'error',
      from: { pathNot: `${ANY}staff-app/src/` },
      to: { path: 'primereact' },
    },
    { name: 'no-circles', severity: 'error', from: {}, to: { circular: true } },
    {
      name: 'everything-is-found',
      severity: 'error',
      from: {},
      to: { couldNotResolve: true },
    },
    {
      name: 'no-test-tools-in-the-app',
      severity: 'error',
      comment:
        'An app may import only libraries that its own package.json lists for the app itself.',
      from: { path: APP, pathNot: '\\.(test\\.tsx?|d\\.ts)$' },
      // The tools are in the package.json of the whole project, so for an app they are "no-pkg".
      to: { dependencyTypes: ['npm-dev', 'npm-no-pkg', 'npm-unknown'] },
    },
  ],
  options: {
    doNotFollow: { path: 'node_modules' },
    tsPreCompilationDeps: true,
    tsConfig: { fileName: 'tsconfig.json' },
    enhancedResolveOptions: {
      exportsFields: ['exports'],
      conditionNames: ['import', 'types', 'browser', 'default'],
    },
  },
};
