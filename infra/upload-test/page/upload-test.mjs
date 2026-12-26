/**
 * Sends invented files in parts straight to S3, as the real page will. It holds no key and no address:
 * both come from a ticket that is made for one visit, and whose name is in the link after "#".
 */

/**
 * @typedef {{ length: number, address: string }} Part
 * @typedef {{ size: number, list: string, parts: Part[] }} Upload
 */

const AT_ONCE = 3;
const TRIES = 3;

/** How long the page waits for a short answer, such as the list of parts. */
const ANSWER = 30_000;

/** How long nothing may move while a part is sent. A slow connection moves, a hanging one doesn't. */
const STILL = 5 * 60_000;

const NOT_S3 = 'an answer that is not from S3';

/** @param {string} id */
function element(id) {
  const found = document.getElementById(id);
  if (!found) throw new Error(`No element ${id}`);
  return found;
}

/** The name of the ticket, after "#" in the link. */
const id = location.hash.slice(1);

/** Where the result stays, so that it survives when the browser is closed. */
const KEPT = 'upload-test:';

/** @param {string} key @returns {{ until: string, lines: string }} */
function kept(key) {
  /** @type {{ until: string, lines: string }} */
  const found = JSON.parse(localStorage.getItem(key) ?? '{"until":"","lines":""}');
  return found;
}

/** Forgets the results of all links that have run out. */
function forgetOld() {
  try {
    for (const key of Object.keys(localStorage)) {
      if (key.startsWith(KEPT) && !(new Date(kept(key).until) > new Date())) {
        localStorage.removeItem(key);
      }
    }
  } catch {
    // Some browsers keep nothing. The page works without it.
  }
}

/** @param {string} until when the link runs out */
function noteFor(until) {
  /** @param {string} line */
  return (line) => {
    const text = `${new Date().toLocaleTimeString('en-AU')}  ${line}\n`;
    element('result').append(text);
    try {
      const lines = kept(KEPT + id).lines + text;
      localStorage.setItem(KEPT + id, JSON.stringify({ until, lines }));
    } catch {
      // As above.
    }
  };
}

/** @param {number} bytes */
const megabytes = (bytes) => `${(bytes / 1_000_000).toFixed(1)} MB`;

/** Random numbers can't be compressed, and look like no file that a filter knows. @param {number} length */
function invented(length) {
  const bytes = new Uint8Array(length);
  // The browser gives at most this many at a time.
  for (let at = 0; at < length; at += 65_536) {
    crypto.getRandomValues(bytes.subarray(at, at + 65_536));
  }
  return new Blob([bytes]);
}

/** Why something didn't arrive. */
class Refused extends Error {
  /** @param {string} message @param {boolean} [final] whether another try can't help */
  constructor(message, final = false) {
    super(message);
    this.final = final;
  }
}

/** What S3 names as the reason. @param {string} text */
const reason = (text) => /<Code>(\w+)<\/Code>/.exec(text)?.[1] ?? NOT_S3;

/**
 * @param {Part} part
 * @param {(sent: number) => void} progress
 * @param {AbortSignal} stop
 * @returns {Promise<void>}
 */
function send(part, progress, stop) {
  return new Promise((done, failed) => {
    if (stop.aborted) {
      failed(new Refused('stopped'));
      return;
    }
    const request = new XMLHttpRequest();
    let still = false;
    const end = () => {
      request.abort();
    };
    const wait = () =>
      setTimeout(() => {
        still = true;
        end();
      }, STILL);
    let waiting = wait();
    stop.addEventListener('abort', end);
    request.upload.onprogress = ({ loaded }) => {
      clearTimeout(waiting);
      waiting = wait();
      progress(loaded);
    };
    request.onloadend = () => {
      clearTimeout(waiting);
      stop.removeEventListener('abort', end);
      const { status } = request;
      if (status === 200) {
        done();
      } else if (still) {
        failed(new Refused(`nothing moved for ${STILL / 60_000} minutes`));
      } else if (status === 0) {
        failed(new Refused('no answer: the connection was cut or blocked'));
      } else {
        const code = reason(request.responseText);
        const again =
          status >= 500 || status === 408 || status === 429 || code === 'RequestTimeout';
        failed(new Refused(`${status}, ${code}`, !again));
      }
    };
    request.open('PUT', part.address);
    request.send(invented(part.length));
  });
}

/** @param {string} address @param {AbortSignal} [stop] */
async function get(address, stop) {
  const control = new AbortController();
  const end = () => {
    control.abort();
  };
  const limit = setTimeout(end, ANSWER);
  stop?.addEventListener('abort', end);
  if (stop?.aborted) end();
  try {
    const answer = await fetch(address, { cache: 'no-store', signal: control.signal });
    return { status: answer.status, text: await answer.text() };
  } catch {
    if (stop?.aborted) throw new Refused('stopped');
    if (control.signal.aborted) throw new Refused(`no answer in ${ANSWER / 1_000} seconds`);
    throw new Refused('can’t be reached from this computer');
  } finally {
    clearTimeout(limit);
    stop?.removeEventListener('abort', end);
  }
}

/** Which parts are there with their whole size, by number from 0. @param {Upload} upload @param {AbortSignal} stop */
async function arrived(upload, stop) {
  const { status, text } = await get(upload.list, stop);
  if (status !== 200) {
    const code = reason(text);
    throw new Refused(
      code === 'NoSuchUpload' ? 'this file was finished already' : `${status}, ${code}`,
    );
  }
  const list = new DOMParser().parseFromString(text, 'application/xml');
  if (list.documentElement.localName !== 'ListPartsResult') {
    throw new Refused(`${status}, ${NOT_S3}`);
  }
  /** @param {Element} part @param {string} name */
  const number = (part, name) => Number(part.getElementsByTagName(name)[0]?.textContent);
  return new Set(
    [...list.getElementsByTagName('Part')]
      .map((part) => ({ at: number(part, 'PartNumber') - 1, size: number(part, 'Size') }))
      .filter(({ at, size }) => upload.parts[at]?.length === size)
      .map(({ at }) => at),
  );
}

/** @param {Upload} upload @param {(line: string) => void} note */
function show(upload, note) {
  const file = `${Math.round(upload.size / 1_000_000)} MB file`;
  const title = `Test file of ${Math.round(upload.size / 1_000_000)} MB`;
  const section = document.createElement('section');
  const heading = document.createElement('h2');
  heading.textContent = title;
  const bar = document.createElement('progress');
  bar.max = upload.size;
  bar.value = 0;
  bar.setAttribute('aria-label', title);
  const state = document.createElement('p');
  state.setAttribute('role', 'status');
  const button = document.createElement('button');
  button.type = 'button';
  button.textContent = `Start the ${file}`;
  section.append(heading, bar, state, button);
  element('files').append(section);

  /** @type {AbortController | undefined} */
  let running;

  async function run(/** @type {AbortController} */ control) {
    const stopped = () => control.signal.aborted;
    const began = performance.now();
    const there = await arrived(upload, control.signal);
    /** @type {Map<number, number>} */
    const sent = new Map([...there].map((at) => [at, upload.parts[at]?.length ?? 0]));
    const before = [...sent.values()].reduce((sum, one) => sum + one, 0);
    if (there.size > 0) {
      note(`${title}: continues after ${there.size} of ${upload.parts.length} parts.`);
    }
    const waiting = upload.parts
      .map((part, at) => ({ part, at }))
      .filter(({ at }) => !there.has(at));
    const update = () => {
      bar.value = [...sent.values()].reduce((sum, one) => sum + one, 0);
    };
    update();

    const work = async () => {
      for (let next = waiting.shift(); next && !stopped(); next = waiting.shift()) {
        const { part, at } = next;
        for (let tries = 1; ; tries++) {
          try {
            await send(
              part,
              (bytes) => {
                sent.set(at, Math.min(bytes, part.length));
                update();
              },
              control.signal,
            );
            sent.set(at, part.length);
            update();
            break;
          } catch (problem) {
            sent.delete(at);
            update();
            if (stopped()) return;
            const { message, final } = /** @type {Refused} */ (problem);
            note(`${title}: part ${at + 1}, try ${tries}: ${message}.`);
            if (final || tries === TRIES) {
              control.abort();
              return;
            }
            await new Promise((done) => setTimeout(done, tries * 2_000));
            if (stopped()) return;
          }
        }
      }
    };
    await Promise.all(Array.from({ length: AT_ONCE }, work));

    const seconds = (performance.now() - began) / 1_000;
    if (stopped()) {
      note(`${title}: stopped at ${megabytes(bar.value)}.`);
      state.textContent = 'Stopped. Press Continue to send the rest.';
      return false;
    }
    // A filter can answer "200" itself. Only what S3 lists has arrived.
    const { size } = await arrived(upload, control.signal);
    if (size < upload.parts.length) {
      throw new Refused(
        `S3 has only ${size} of ${upload.parts.length} parts, although each was answered with 200. Something between answers in place of S3`,
      );
    }
    const speed = megabytes((upload.size - before) / seconds);
    note(`${title}: everything arrived. ${seconds.toFixed(0)} seconds, ${speed} a second.`);
    state.textContent = 'Everything arrived.';
    return true;
  }

  button.addEventListener('click', () => {
    if (running) {
      running.abort();
      return;
    }
    const control = new AbortController();
    running = control;
    button.textContent = `Stop the ${file}`;
    state.textContent = 'Sending. Leave this page open.';
    note(`${title}: started.`);
    void run(control)
      .catch((/** @type {unknown} */ problem) => {
        if (control.signal.aborted) {
          note(`${title}: stopped.`);
          state.textContent = 'Stopped. Press Continue to send the rest.';
          return false;
        }
        note(`${title}: the storage: ${problem instanceof Error ? problem.message : 'unknown'}.`);
        state.textContent = 'It did not work. See the result below.';
        return false;
      })
      .then((finished) => {
        running = undefined;
        button.textContent = `Continue the ${file}`;
        button.hidden = finished;
      });
  });
}

async function open() {
  forgetOld();
  if (!/^[0-9a-f]{32}$/.test(id)) throw new Error('This link is not complete.');
  try {
    element('result').textContent = kept(KEPT + id).lines;
  } catch {
    // As above.
  }
  const { status, text } = await get(`tickets/${id}.json`).catch(
    (/** @type {unknown} */ problem) => {
      throw new Error(
        `The ticket of this link: ${problem instanceof Error ? problem.message : ''}.`,
      );
    },
  );
  // Without the right to list, S3 says AccessDenied when something is missing.
  if (status !== 200 && ['AccessDenied', 'NoSuchKey'].includes(reason(text))) {
    throw new Error('This link has run out.');
  }
  if (status !== 200) {
    throw new Error(
      `The ticket of this link was refused with ${status}, perhaps by a filter of this network.`,
    );
  }
  /** @type {{ until: string, uploads: Upload[] }} */
  let ticket;
  try {
    ticket = JSON.parse(text);
  } catch {
    throw new Error(
      'Something else came in place of the ticket of this link, perhaps from a filter of this network.',
    );
  }
  if (new Date(ticket.until) < new Date()) throw new Error('This link has run out.');
  const note = noteFor(ticket.until);
  note(navigator.userAgent);
  for (const upload of ticket.uploads) show(upload, note);
}

// Another link in the same tab changes only the part after "#", and the browser then loads nothing.
addEventListener('hashchange', () => {
  location.reload();
});

open().catch((/** @type {unknown} */ problem) => {
  element('problem').textContent =
    problem instanceof Error ? problem.message : 'The page could not be opened.';
});
