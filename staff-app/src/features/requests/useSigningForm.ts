import { useCallback, useEffect, useRef, useState } from 'react';
import {
  formProgress,
  showFormCode,
  type CodeDevice,
  type CodeResult,
  type FormCode,
  type FormProgress,
} from '../../api/signingForms';

const LONGEST_WAIT = 4000;
/** While somebody waits for the device, and otherwise. Never while nobody looks at the page. */
const SOON = 5000;
const LATER = 30_000;
/** So many questions without an answer are no chance any more. */
const SEVERAL = 3;

const WAITS_FOR_DEVICE: readonly string[] = ['CODE_SHOWN', 'OPENED', 'READING'];

export type Refused = Exclude<CodeResult, { result: 'done' | 'session-changed' }>;

/** The code that this page shows, and how far the form got, also when another page showed the code. */
export function useSigningForm(
  practice: string,
  pack: string,
  email: string,
  onSessionChanged: () => void,
  /** The Patient has signed, so there is something new to see. */
  onSigned: () => void,
) {
  const [progress, setProgress] = useState<FormProgress>();
  /** Only here, so that it is gone with the page. */
  const [code, setCode] = useState<FormCode>();
  const [now, setNow] = useState(() => performance.now());
  /** The device whose code is on its way. */
  const [busy, setBusy] = useState<CodeDevice>();
  const [problem, setProblem] = useState<Refused | { result: 'failed' }>();
  /** Why nothing more can be said about the form. */
  const [stopped, setStopped] = useState<Refused>();
  /** The server didn't answer several times. */
  const [isOld, setOld] = useState(false);
  const waits = useRef(false);
  /**
   * Goes up with each new code. The state starts the questions again, and the other one is there at
   * once, so that no answer from before counts.
   */
  const rounds = useRef(0);
  const [round, setRound] = useState(0);
  const begin = useCallback(() => {
    rounds.current++;
    setRound(rounds.current);
  }, []);

  useEffect(() => {
    const closed = new AbortController();
    let next: ReturnType<typeof setTimeout> | undefined;
    let isAsking = false;
    /** Somebody or the network came back while a question was on its way, which may be lost. */
    let isAskedAgain = false;
    let failures = 0;

    async function ask() {
      if (isAsking || busy) {
        return;
      }
      isAsking = true;
      clearTimeout(next);
      const roundBefore = rounds.current;
      const asked = performance.now();
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(LONGEST_WAIT)]);
      const answer = await formProgress(practice, pack, email, signal).catch(() => undefined);
      isAsking = false;
      const isNext = isAskedAgain;
      isAskedAgain = false;
      if (closed.signal.aborted || rounds.current !== roundBefore) {
        return;
      }
      failures = answer ? 0 : failures + 1;
      setOld(failures >= SEVERAL);
      if (answer?.result === 'session-changed') {
        onSessionChanged();
      } else if (answer?.result === 'done') {
        const { shown } = answer;
        setProgress(shown);
        setStopped(undefined);
        // The stage is only about codes.
        if (shown.stage === 'SIGNED' || shown.emailed?.state === 'SIGNED') {
          onSigned();
        }
        waits.current = WAITS_FOR_DEVICE.includes(shown.stage);
        const endsAt = asked + (shown.secondsLeft ?? 0) * 1000;
        // Used, or another one was shown somewhere else.
        setCode((own) =>
          own && shown.stage === 'CODE_SHOWN' && own.form === shown.form
            ? { ...own, endsAt }
            : undefined,
        );
      } else if (answer) {
        // Whatever the page knew, the code opens nothing now.
        setStopped(answer);
        setProgress(undefined);
        setCode(undefined);
        waits.current = false;
      }
      // Whoever comes back asks at once.
      if (document.visibilityState === 'visible') {
        // Without an answer, the device can still be waited for.
        next = setTimeout(() => void ask(), isNext ? 0 : waits.current ? SOON : LATER);
      }
    }
    void ask();

    const onLook = () => {
      if (document.visibilityState === 'visible') {
        isAskedAgain = isAsking;
        void ask();
      } else {
        clearTimeout(next);
      }
    };
    document.addEventListener('visibilitychange', onLook);
    // The network is back.
    window.addEventListener('online', onLook);
    return () => {
      closed.abort();
      clearTimeout(next);
      document.removeEventListener('visibilitychange', onLook);
      window.removeEventListener('online', onLook);
    };
  }, [practice, pack, email, onSessionChanged, onSigned, round, busy]);

  // The time that is left, and its end also without the server.
  useEffect(() => {
    if (!code) {
      return;
    }
    const clock = setInterval(() => {
      setNow(performance.now());
    }, 1000);
    return () => {
      clearInterval(clock);
    };
  }, [code]);

  const show = async (device: CodeDevice) => {
    setBusy(device);
    setProblem(undefined);
    const answer = await showFormCode(practice, pack, email, device).catch(
      () => ({ result: 'failed' }) as const,
    );
    if (answer.result === 'done') {
      setNow(performance.now());
      setCode(answer.shown);
      // What was emailed goes on.
      setProgress((before) => ({
        ...{ stage: 'CODE_SHOWN', device, canEmail: before?.canEmail ?? false },
        ...(before?.emailed && { emailed: before.emailed }),
      }));
      setStopped(undefined);
      waits.current = true;
    } else if (answer.result === 'session-changed') {
      onSessionChanged();
    } else {
      setProblem(answer);
    }
    // Also after a failure, because perhaps the last code ended all the same.
    begin();
    setBusy(undefined);
  };

  const isOver = code !== undefined && now >= code.endsAt;
  const shown: FormProgress | undefined =
    isOver && progress?.stage === 'CODE_SHOWN' ? { ...progress, stage: 'CODE_TOO_OLD' } : progress;
  return {
    progress: shown,
    code: isOver ? undefined : code,
    minutesLeft: code ? Math.max(1, Math.ceil((code.endsAt - now) / 60_000)) : 0,
    busy,
    problem,
    stopped,
    isOld,
    show: (device: CodeDevice) => void show(device),
    askAgain: begin,
  };
}
