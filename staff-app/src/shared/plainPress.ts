import type { MouseEvent } from 'react';

/** The link opens here, and not in another tab or window. */
export const isPlainPress = (event: MouseEvent) =>
  event.button === 0 && !event.metaKey && !event.ctrlKey && !event.shiftKey && !event.altKey;

/**
 * The mouse went down on the link, but was let go somewhere else. Firefox can open the link then too,
 * when it can't be dragged. A key has no place: Firefox says that it was pressed in the corner.
 */
export function isLetGoElsewhere(event: MouseEvent<Element, PointerEvent | globalThis.MouseEvent>) {
  const { clientX, clientY, currentTarget, nativeEvent } = event;
  if (!('pointerType' in nativeEvent) || nativeEvent.pointerType === '') {
    return false;
  }
  // Some browsers give the place of the mouse in whole pixels.
  const { left, right, top, bottom } = currentTarget.getBoundingClientRect();
  return (
    clientX < Math.floor(left) ||
    clientX > Math.ceil(right) ||
    clientY < Math.floor(top) ||
    clientY > Math.ceil(bottom)
  );
}
