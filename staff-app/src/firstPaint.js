// Runs before the page is painted, so that a chosen mode or palette never flashes in another one. It
// is a file of its own, because the security headers refuse scripts inside a page. See
// shared/lastMode.ts and shared/lastPalette.ts.
try {
  const { dataset } = document.documentElement;
  const mode = localStorage.getItem('mode');
  if (mode === 'light' || mode === 'dark') {
    dataset.mode = mode;
  }
  // Not on the pages that set up a sign-in: they can be for somebody else.
  const [, palette, end] = /(?:^|; )__Host-palette=(\w+)\.(\d+)/.exec(document.cookie) ?? [];
  if (Date.now() < Number(end) && !/^\/(set-up|join|reset)(\/|$)/i.test(location.pathname)) {
    dataset.palette = palette;
  }
} catch {
  // The browser keeps nothing. Then the page starts in the mode of the computer, and in Lavender.
}
