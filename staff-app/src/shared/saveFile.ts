/** The browser saves it. It never opens it, whatever is in it. */
export function saveFile(content: Blob, name: string) {
  const address = URL.createObjectURL(content);
  const link = document.createElement('a');
  link.href = address;
  link.download = name;
  link.click();
  // Some browsers begin only after a moment.
  setTimeout(() => {
    URL.revokeObjectURL(address);
  }, 60_000);
}
