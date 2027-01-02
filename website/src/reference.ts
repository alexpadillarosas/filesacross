/**
 * The box for the Reference. It sends the browser on, and checks and keeps nothing. The Reference
 * stands behind #, which browsers never send, so that no server and no log sees it.
 */
const NEXT = 'https://secure.filesacross.com/#reference=';

const form = document.querySelector<HTMLFormElement>('[data-reference]');
const field = form?.querySelector('input');
const problem = form?.querySelector<HTMLElement>('[role=alert]');

if (form && field && problem) {
  form.addEventListener('submit', (event) => {
    event.preventDefault();
    const reference = field.value.trim();
    const isMissing = reference === '';
    problem.textContent = isMissing ? (problem.dataset.empty ?? '') : '';
    field.setAttribute('aria-invalid', String(isMissing));
    if (isMissing) {
      field.focus();
    } else {
      // Half of a sign can't be in an address. Older browsers don't have toWellFormed for this.
      const whole = reference.replace(/\p{Surrogate}/gu, '\uFFFD');
      location.assign(NEXT + encodeURIComponent(whole));
    }
  });
  // Whoever comes back finds an empty box, also on a shared computer.
  addEventListener('pagehide', () => {
    form.reset();
    problem.textContent = '';
    field.removeAttribute('aria-invalid');
  });
  for (const element of document.querySelectorAll<HTMLElement>('[data-without-script]')) {
    element.hidden = true;
  }
  form.hidden = false;
}
