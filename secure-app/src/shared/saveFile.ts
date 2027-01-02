/**
 * Long enough for somebody whom the browser asks where to save it, and who is called away. The file
 * is in the memory of the browser until then, so nothing keeps it longer.
 */
const KEPT = 10 * 60_000;

/**
 * The browser saves it. It never opens it, whatever is in it.
 *
 * @returns what gives the file back before its time. The browser goes on with a save that has begun
 */
export function saveFile(content: Blob, name: string): () => void {
  const address = URL.createObjectURL(content);
  const link = document.createElement('a');
  link.href = address;
  link.download = name;
  link.click();
  const giveBack = () => {
    clearTimeout(later);
    URL.revokeObjectURL(address);
  };
  const later = setTimeout(giveBack, KEPT);
  return giveBack;
}
