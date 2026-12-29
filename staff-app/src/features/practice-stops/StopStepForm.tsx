import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  changeStops,
  type PracticeStops,
  type StopKind,
  type StopStep,
  type WrongStop,
} from '../../api/practiceStops';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextArea } from '../../shared/TextArea';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { newestStop, openStop, WhichPractice } from './StopFacts';
import { WhoCanSignIn } from './WhoCanSignIn';

const EFFECTS = {
  suspend: ['everything', 'links', 'signIns', 'opened', 'kept', 'others'],
  end: ['works', 'again', 'time', 'over'],
  stopNew: ['new', 'open', 'signed'],
  allowNew: ['all'],
} as const satisfies Record<StopKind, readonly string[]>;

interface StopStepFormProps {
  kind: StopKind;
  /** As it was when the question was asked. */
  practice: PracticeStops;
  /** Typed before. It stays when somebody goes back to look at something. */
  reason: string;
  onReason: (reason: string) => void;
  /** With what is there now, and whether this press did it or it was so already. */
  onDone: (now: PracticeStops) => void;
  /** Nothing was changed, because the page showed something older. */
  onChanged: () => void;
  /** With whether the page before must be loaded again, because a try may have worked. */
  onBack: (isUnsure: boolean) => void;
  onSessionChanged: () => void;
}

/** What happens then, before anything happens. The button names the practice. */
export function StopStepForm(props: StopStepFormProps) {
  const { kind, practice, reason, onReason, onDone, onChanged, onBack, onSessionChanged } = props;
  const { t } = useTranslation();
  const [resetsDone, setResetsDone] = useState(false);
  const [isListShown, setListShown] = useState(false);
  const [wrong, setWrong] = useState<WrongStop>();
  const [failed, setFailed] = useState(false);
  /** Since the first try without an answer. */
  const [isUnsure, setUnsure] = useState(false);
  const [busy, setBusy] = useState(false);
  const onShown = useCallback(() => {
    setListShown(true);
  }, []);
  const needsReason = kind === 'suspend' || kind === 'stopNew';
  const ofKind = kind === 'suspend' || kind === 'end' ? 'SUSPENDED' : 'NO_NEW_REQUESTS';

  function step(): StopStep | undefined {
    if (needsReason) {
      return { kind, reason, seen: newestStop(practice, ofKind)?.id };
    }
    const stop = openStop(practice, ofKind)?.id;
    if (!stop) {
      return undefined;
    }
    return kind === 'end' ? { kind, stop, resetsDone } : { kind, stop };
  }

  // A question that must be asked again before suspending or ending belongs here, before "send".
  async function send(what: StopStep) {
    setBusy(true);
    setWrong(undefined);
    setFailed(false);
    const answer = await changeStops(practice.id, what).catch(
      () => ({ result: 'failed' }) as const,
    );
    setBusy(false);
    switch (answer.result) {
      case 'done':
        onDone(answer.now);
        break;
      case 'wrong':
        setWrong(answer.why);
        break;
      case 'stop-changed':
      case 'not-found':
        onChanged();
        break;
      default:
        setFailed(true);
        setUnsure(true);
        if (answer.result === 'session-changed') {
          onSessionChanged();
        }
    }
  }

  return (
    <form
      noValidate
      className="grid w-full gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        const what = step();
        if (!busy && what) {
          void send(what);
        }
      }}
    >
      <WhichPractice practice={practice} />
      {kind === 'suspend' && (
        <p>
          {t('stops.openNow', { count: practice.openRequests })}{' '}
          {t('stops.peopleNow', { count: practice.people })}
        </p>
      )}
      <ul className="grid list-disc gap-1 pl-5">
        {EFFECTS[kind].map((effect) => (
          <li key={effect}>{t(`stops.effect.${kind}.${effect}` as 'stops.effect.end.works')}</li>
        ))}
      </ul>
      {kind === 'end' && (
        <>
          <WhoCanSignIn
            practice={practice.id}
            onShown={onShown}
            onSessionChanged={onSessionChanged}
          />
          {isListShown && (
            <Tick
              label={t('stops.resetsDone')}
              checked={resetsDone}
              readOnly={busy}
              problem={
                wrong === 'resets-not-confirmed' ? t('stops.wrong.resets-not-confirmed') : undefined
              }
              onChange={(value) => {
                setResetsDone(value);
                setWrong(undefined);
              }}
            />
          )}
        </>
      )}
      {needsReason && (
        <TextArea
          label={t('stops.reason')}
          help={t('stops.reasonHelp')}
          value={reason}
          readOnly={busy}
          startsWithFocus={false}
          onChange={(value) => {
            if (!busy) {
              onReason(value);
              setWrong(undefined);
            }
          }}
          problem={wrong && t(`stops.wrong.${wrong}`)}
        />
      )}
      <Problem takesFocus text={failed ? t('stops.failed') : undefined} />
      {(kind !== 'end' || isListShown) && (
        <MainButton
          label={busy ? t('stops.busy') : t(`stops.now.${kind}`, { name: practice.name })}
          busy={busy}
        />
      )}
      <TextButton
        label={t(isUnsure ? 'stops.backUnsure' : 'stops.back')}
        busy={busy}
        onClick={() => {
          onBack(isUnsure);
        }}
      />
    </form>
  );
}
