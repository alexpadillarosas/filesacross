/** From when it is sent, with a second try. */
const LONGEST_WAIT = 20_000;

/** The last question of one person in one practice, wherever on this page it came from. */
let last: { whose: string; ended: Promise<unknown> } | undefined;

/** Whoever is next waits for nothing that was asked before. */
export function forgetQuestions(): void {
  last = undefined;
}

/**
 * The server lets one person ask only a few things at once, and goes on with a question that nobody
 * waits for any more. So the next one waits for its end, or quick typing would be refused. One that
 * nobody waits for when its turn comes is never sent.
 *
 * @param signal of whoever waits. It doesn't end a question that was sent
 */
export function oneAtATime<Answer>(
  whose: string,
  ask: (ends: AbortSignal) => Promise<Answer>,
  signal: AbortSignal,
): Promise<Answer> {
  const before = last?.whose === whose ? last.ended : Promise.resolve();
  const mine = before.then(() => {
    signal.throwIfAborted();
    return ask(AbortSignal.timeout(LONGEST_WAIT));
  });
  last = { whose, ended: mine.catch(() => undefined) };
  return new Promise((resolve, reject) => {
    const stop = () => {
      reject(new DOMException('Nobody waits for it', 'AbortError'));
    };
    signal.addEventListener('abort', stop, { once: true });
    if (signal.aborted) {
      stop();
    }
    mine.then(resolve, reject);
  });
}
