/** The page itself has it when what had it is gone. A keyboard would begin at the top again. */
export const isFocusLost = () =>
  document.activeElement === null || document.activeElement === document.body;

/** On the part of a page that has its own heading, such as the panel beside the Map. */
const PANEL = '[data-panel]';
/** What had the focus last, and the panel around it. Both can be gone by now. */
let last: { element: Element; panel: HTMLElement | null } | undefined;

document.addEventListener('focusin', ({ target }) => {
  if (target instanceof Element) {
    last = { element: target, panel: target.closest<HTMLElement>(PANEL) };
  }
});

/** Nothing of a panel is kept once it is closed, and nothing at all once somebody signed out. */
export function forgetFocus(panel?: HTMLElement): void {
  if (!panel || last?.panel === panel) {
    last = undefined;
  }
}

/** Of the panel that somebody was in, as long as that is there. Otherwise of the page. */
export const heading = () =>
  (last?.panel?.isConnected ? last.panel.querySelector<HTMLElement>('h2') : null) ??
  document.querySelector<HTMLElement>('h1');

/** What had the focus in there is gone or hidden. Not when somebody only pressed beside it. */
export const hasLostFocus = (panel: HTMLElement) =>
  last?.panel === panel &&
  (isFocusLost() || document.activeElement === last.element) &&
  (!last.element.isConnected || last.element.closest('[hidden]') !== null);

/** Of the panel, whoever is where. */
export const panelHeading = () => document.querySelector<HTMLElement>(`${PANEL} h2`);
