import { useEffect } from 'react';

const isTextField = (target: EventTarget | null) =>
  (target instanceof HTMLTextAreaElement ||
    (target instanceof HTMLInputElement &&
      ['text', 'search', 'email', 'tel'].includes(target.type))) &&
  !target.readOnly;

/** Words that somebody moves into a text field are theirs. A link or a picture also has text. */
const isOnlyText = (data: DataTransfer | null) =>
  data !== null &&
  data.types.includes('text/plain') &&
  !data.types.some((type) => type === 'Files' || type === 'text/uri-list');

/**
 * Nothing on this page can be dropped anywhere. A browser would open a file in place of the page, or
 * put its address into a field.
 */
export function useNoDrop(): void {
  useEffect(() => {
    const refuse = (event: DragEvent) => {
      if (isTextField(event.target) && isOnlyText(event.dataTransfer)) {
        return;
      }
      event.preventDefault();
      if (event.dataTransfer) {
        event.dataTransfer.dropEffect = 'none';
      }
    };
    window.addEventListener('dragover', refuse);
    window.addEventListener('drop', refuse);
    return () => {
      window.removeEventListener('dragover', refuse);
      window.removeEventListener('drop', refuse);
    };
  }, []);
}
