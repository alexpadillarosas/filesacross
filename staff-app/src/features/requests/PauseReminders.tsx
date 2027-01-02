import { useContext, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  endPause,
  pauseReminders,
  type LongerLink,
  type PauseResult,
  type WrongPauseDay,
} from '../../api/pauses';
import type { OpenedRequest } from '../../api/requests';
import { longDateWithWeekday, writtenDate } from '../../shared/dates';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextArea } from '../../shared/TextArea';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { ifTooLate, useWhenItCloses } from './round';
import type { Reload } from './WhoSigned';
import { WithoutNames } from './withoutNames';

export interface PauseRemindersProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

type Refusal =
  | Exclude<
      PauseResult,
      { result: 'done' | 'session-changed' | 'day-wrong' | 'link-too-short' | 'reason-too-long' }
    >
  | { result: 'failed' };

/** Whatever the page showed is still so after these. */
const NOTHING_NEW: readonly Refusal['result'][] = ['failed', 'temporarily-unavailable', 'limit'];

interface Typed {
  until: string;
  reason: string;
  /** The day of the pause that the page showed when this was opened, or since somebody heard of another one. */
  shown: string | undefined;
}

/** Where the reason stands, for whoever has to show the names first. */
const REASON = 'reason-of-pause';

/** The two days on which reminders wait, and how Staff choose their own. */
export function PauseReminders(props: PauseRemindersProps) {
  const { practice, email, request, onChanged, reload, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const limitText = useLimitText('pause.limit');
  const showFirst = useContext(WithoutNames);
  /** What is typed, while the form is open. */
  const [typed, setTyped] = useState<Typed>();
  /** The server said that there is another pause than the form began with, and the page doesn't show it yet. */
  const [hasHeard, setHasHeard] = useState(false);
  /** What the server asked back about it. */
  const [longer, setLonger] = useState<LongerLink>();
  /** From there, when the answer was no. */
  const [latest, setLatest] = useState<string>();
  const [wrong, setWrong] = useState<WrongPauseDay | 'reason'>();
  const [refusal, setRefusal] = useState<Refusal>();
  const [busy, setBusy] = useState<'pause' | 'end'>();
  const [done, setDone] = useState<'paused' | 'changed' | 'ended'>();
  /** The form was closed without saving, so its button gets the focus back. */
  const [kept, setKept] = useState(false);
  const reminders = request.sent?.reminders;
  const { pausedUntil, pauseReason, askedOn, firstDay, lastDay, goOn } = reminders ?? {};
  // The server sends null for what there isn't.
  const possible = firstDay && lastDay ? { firstDay, lastDay } : undefined;
  const day = (one: string) => longDateWithWeekday(one, i18n.language);

  useWhenItCloses(request, () => {
    setTyped(undefined);
    setLonger(undefined);
    setWrong(undefined);
    setDone(undefined);
    setRefusal(ifTooLate);
  });
  if (typed && hasHeard && typed.shown !== (pausedUntil ?? undefined)) {
    setTyped({ ...typed, shown: pausedUntil ?? undefined });
    setHasHeard(false);
  }

  if (!pausedUntil && !askedOn && !possible && !done && !refusal) {
    return null;
  }

  function begin(what: 'pause' | 'end') {
    setBusy(what);
    setWrong(undefined);
    setRefusal(undefined);
    setDone(undefined);
  }

  function refuse(answer: Refusal | { result: 'session-changed' }) {
    if (answer.result === 'session-changed') {
      setRefusal({ result: 'failed' });
      onSessionChanged();
      return;
    }
    setRefusal(answer);
    setHasHeard(answer.result === 'request-changed');
    if (!NOTHING_NEW.includes(answer.result)) {
      onChanged();
    }
  }

  async function pause({ until, reason, shown }: Typed, extendTo?: string) {
    begin('pause');
    const answer = await pauseReminders(practice, request.id, email, {
      ...{ until, reason, shown, extendTo },
    }).catch(() => ({ result: 'failed' }) as const);
    setBusy(undefined);
    // What it asked isn't so any more, or is answered. Only a lost answer can be tried again there.
    if (answer.result !== 'failed' && answer.result !== 'temporarily-unavailable') {
      setLonger(undefined);
    }
    switch (answer.result) {
      case 'done':
        setTyped(undefined);
        setDone(shown ? 'changed' : 'paused');
        onChanged();
        break;
      case 'day-wrong':
        setWrong(answer.wrong);
        break;
      case 'reason-too-long':
        setWrong('reason');
        break;
      case 'link-too-short':
        setLonger(answer.link);
        break;
      default:
        refuse(answer);
    }
  }

  async function end(shown: string) {
    begin('end');
    const answer = await endPause(practice, request.id, email, shown).catch(
      () => ({ result: 'failed' }) as const,
    );
    setBusy(undefined);
    if (answer.result === 'done') {
      setTyped(undefined);
      setDone('ended');
      onChanged();
    } else {
      refuse(answer);
    }
  }

  function open() {
    setLatest(undefined);
    setTyped({
      until: writtenDate(pausedUntil ?? ''),
      reason: pauseReason ?? '',
      shown: pausedUntil ?? undefined,
    });
    setHasHeard(false);
    setDone(undefined);
    setRefusal(undefined);
    setKept(false);
  }

  // In some statuses nobody is reminded, and then it says nothing about what follows.
  const ended = goOn ? 'ended' : goOn === false ? 'endedNone' : 'endedOnly';
  const problem =
    refusal &&
    (refusal.result === 'limit' ? limitText(refusal) : t(`pause.refused.${refusal.result}`));
  return (
    <div className="grid w-full justify-items-start gap-3">
      <News takesFocus text={done && t(`pause.done.${done === 'ended' ? ended : done}`)} />
      {askedOn && <p>{t('pause.asked', { day: day(askedOn) })}</p>}
      {pausedUntil && (
        <>
          <p>
            <strong>{t('pause.until', { day: day(pausedUntil) })}</strong>
            {reminders?.linkWorks && ` ${t('pause.linkWorks')}`}
          </p>
          {pauseReason &&
            (showFirst ? (
              <TextButton
                label={t('map.panel.details')}
                onClick={() => {
                  showFirst(REASON);
                }}
              />
            ) : (
              <p id={REASON} tabIndex={-1} className="wrap-anywhere">
                {t('pause.reasonIs')} <span dir="auto">{pauseReason}</span>
              </p>
            ))}
        </>
      )}
      <Problem takesFocus text={problem} />
      {(done ?? refusal) && reload === 'failed' && (
        <>
          <Problem text={t('pause.notLoaded')} />
          <TextButton label={t('pause.again')} onClick={onChanged} />
        </>
      )}
      {typed && possible ? (
        longer ? (
          <Longer
            link={longer}
            busy={busy !== undefined}
            onYes={() => void pause(typed, longer.extendTo)}
            onNo={() => {
              setLatest(longer.latest);
              setLonger(undefined);
              setRefusal(undefined);
            }}
          />
        ) : (
          <PauseForm
            {...{ typed, wrong, latest }}
            {...possible}
            isChange={Boolean(pausedUntil)}
            goOn={Boolean(goOn)}
            savedReason={pauseReason ?? ''}
            busy={busy !== undefined}
            onTyped={(now) => {
              setTyped(now);
              setWrong(undefined);
            }}
            onSave={() => void pause(typed)}
            onKeep={() => {
              setTyped(undefined);
              setWrong(undefined);
              setRefusal(undefined);
              setKept(true);
            }}
          />
        )
      ) : (
        <>
          {possible && (
            <TextButton
              label={t(pausedUntil ? 'pause.change' : 'pause.start')}
              startsWithFocus={kept}
              busy={busy !== undefined}
              onClick={
                showFirst && pauseReason
                  ? () => {
                      // The form would show it.
                      showFirst(REASON);
                    }
                  : open
              }
            />
          )}
          {pausedUntil && (
            <TextButton
              label={t(busy === 'end' ? 'pause.busy' : 'pause.end')}
              busy={busy !== undefined}
              onClick={() => void end(pausedUntil)}
            />
          )}
        </>
      )}
    </div>
  );
}

interface PauseFormProps {
  typed: Typed;
  wrong: WrongPauseDay | 'reason' | undefined;
  firstDay: string;
  lastDay: string;
  /** The last day for which the link can stay as it is, once somebody said no to a longer one. */
  latest: string | undefined;
  isChange: boolean;
  /** Whether any reminder of the practice follows after it. */
  goOn: boolean;
  savedReason: string;
  busy: boolean;
  onTyped: (typed: Typed) => void;
  onSave: () => void;
  onKeep: () => void;
}

function PauseForm(props: PauseFormProps) {
  const { typed, wrong, firstDay, lastDay, latest, isChange, goOn, savedReason, busy } = props;
  const { onTyped, onSave, onKeep } = props;
  const { t, i18n } = useTranslation();
  // Somebody can write about the Patient.
  const areHidden = useContext(WithoutNames) !== undefined;
  const days = (first: string, last: string) => ({
    first: longDateWithWeekday(first, i18n.language),
    last: longDateWithWeekday(last, i18n.language),
  });
  const day = wrong === 'reason' ? undefined : wrong;
  return (
    <form
      noValidate
      className="grid w-full gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          onSave();
        }
      }}
    >
      {latest && (
        <p>{t('pause.longerLatest', { day: longDateWithWeekday(latest, i18n.language) })}</p>
      )}
      <Field
        kind="text"
        label={t('pause.day')}
        help={t(goOn ? 'pause.dayHelp' : 'pause.dayHelpNone', days(firstDay, lastDay))}
        autoComplete="off"
        startsWithFocus
        value={typed.until}
        readOnly={busy}
        problem={day && t(`pause.wrong.${day.why}`, days(day.first, day.last))}
        onChange={(until) => {
          onTyped({ ...typed, until });
        }}
      />
      <TextArea
        label={t('pause.reason')}
        help={t('pause.reasonHelp')}
        rows={2}
        dir="auto"
        value={typed.reason}
        kept={savedReason}
        hidden={areHidden ? t('pause.reasonHidden') : undefined}
        readOnly={busy}
        startsWithFocus={false}
        problem={wrong === 'reason' ? t('pause.reasonTooLong') : undefined}
        onChange={(reason) => {
          onTyped({ ...typed, reason });
        }}
      />
      <div className="justify-self-start">
        <MainButton
          label={t(busy ? 'pause.busy' : isChange ? 'pause.save' : 'pause.start')}
          busy={busy}
        />
      </div>
      <TextButton label={t('pause.keep')} busy={busy} onClick={onKeep} />
    </form>
  );
}

/** The same link works for longer, or the pause must be shorter. */
function Longer(props: { link: LongerLink; busy: boolean; onYes: () => void; onNo: () => void }) {
  const { link, busy, onYes, onNo } = props;
  const { t, i18n } = useTranslation();
  const day = (one: string) => longDateWithWeekday(one, i18n.language);
  return (
    <>
      <Problem
        takesFocus
        text={t('pause.longer', { end: day(link.linkEnds), newEnd: day(link.extendTo) })}
      />
      <p>{t('pause.longerHelp')}</p>
      {link.latest && <p>{t('pause.longerLatest', { day: day(link.latest) })}</p>}
      <div className="justify-self-start">
        <MainButton label={t(busy ? 'pause.busy' : 'pause.extend')} busy={busy} onClick={onYes} />
      </div>
      <TextButton label={t('pause.earlier')} busy={busy} onClick={onNo} />
    </>
  );
}
