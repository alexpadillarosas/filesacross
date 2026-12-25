/**
 * The page of a Request, or the form of a SigningPack, that this tab shows. While it stays there, also
 * when it is loaded again, it is one opening. After another page, or when the browser comes back to
 * it, it is another one.
 */
interface OpenedPage {
  /** Or the SigningPack. */
  request: string;
  page: string;
}

const KEY = 'opened-request';
let shown: OpenedPage | undefined;

export function forgetOpenedPage(): void {
  shown = undefined;
  try {
    sessionStorage.removeItem(KEY);
  } catch {
    // Storage can be blocked. Then each reload counts as another opening.
  }
}

/** Only IDs, which say nothing about a Patient. */
function kept(): OpenedPage | undefined {
  try {
    const [request, page] = sessionStorage.getItem(KEY)?.split(' ') ?? [];
    return request && page ? { request, page } : undefined;
  } catch {
    return undefined;
  }
}

/** The same ID for as long as this page is open. */
export function openedPage(request: string): string {
  shown ??= kept();
  if (shown?.request !== request) {
    shown = { request, page: crypto.randomUUID() };
    try {
      sessionStorage.setItem(KEY, `${request} ${shown.page}`);
    } catch {
      // As above.
    }
  }
  return shown.page;
}

/** When the app starts: only a reload goes on with what the tab showed before. */
export function startOpenedPage(): void {
  const [navigation] = performance.getEntriesByType('navigation');
  if (!navigation || !('type' in navigation) || navigation.type !== 'reload') {
    forgetOpenedPage();
  }
  // The browser can also bring back a whole page as it was.
  window.addEventListener('pageshow', (event) => {
    if (event.persisted) {
      forgetOpenedPage();
    }
  });
}
