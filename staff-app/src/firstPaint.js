// Runs before the page is painted, so that a chosen mode never flashes in the other one. It is a
// file of its own, because the security headers refuse scripts inside a page. See shared/lastMode.ts.
try {
  const mode = localStorage.getItem('mode');
  if (mode === 'light' || mode === 'dark') {
    document.documentElement.dataset.mode = mode;
  }
} catch {
  // The browser keeps nothing. Then the page starts in the mode of the computer.
}
