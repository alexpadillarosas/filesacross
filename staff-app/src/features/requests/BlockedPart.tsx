import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { MoreFilesResult } from '../../api/moreFiles';
import type { OpenedRequest } from '../../api/requests';
import { askForRightFiles } from '../../api/wrongPatient';
import { longDate } from '../../shared/dates';
import { isolated } from '../../shared/isolated';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { AdditionsWarning, EndsAdding, useAdditions } from './Adding';
import { MissingForOne } from './Missing';
import { useDayText } from './useDayText';
import type { Reload } from './WhoSigned';

interface BlockedPartProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

type Outcome =
  Exclude<MoreFilesResult, { result: 'done' | 'session-changed' }> | { result: 'failed' };

/** Whatever the page showed is still so after these. */
const NOTHING_NEW: readonly Outcome['result'][] = ['temporarily-unavailable', 'limit'];

/**
 * What is blocked because it may be somebody else's, and when it is deleted. Never which files, and
 * never whose. It also asks for the right ones, when something was in the way at first.
 */
export function BlockedPart(props: BlockedPartProps) {
  const { practice, email, request, onChanged, reload, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const limitText = useLimitText('sending.limit');
  const [busy, setBusy] = useState(false);
  const [outcome, setOutcome] = useState<Outcome>();
  const [isDone, setDone] = useState(false);
  const [isWarning, setWarning] = useState(false);
  const { blocking, moreFiles } = request;
  const all = blocking?.files ?? [];
  const dayText = useDayText([...new Set(all.map(({ at }) => at))]);
  const isLooking = outcome !== undefined && reload === 'loading';
  const additions = useAdditions(
    request.adding,
    outcome?.result === 'additions-running' && reload !== undefined,
    !busy && reload === undefined,
  );
  if (isWarning && !busy && !isLooking && !additions.isWarned) {
    setWarning(false);
  }
  const isWaiting = blocking?.waiting === true;
  if (isDone && isWaiting && !busy && reload === undefined) {
    // Somebody blocked others since.
    setDone(false);
  }
  const name = isolated(request.oldPractice.name);
  const address = moreFiles?.missing.length === 0 ? moreFiles.address : undefined;

  async function ask(address: string) {
    if (additions.isWarned && !isWarning) {
      setOutcome(undefined);
      setWarning(true);
      return;
    }
    const { sentAt } = additions;
    additions.accept(sentAt);
    const shown = { address, ...(sentAt !== undefined && { endsAdditions: sentAt }) };
    const press = () => askForRightFiles(practice, request.id, email, shown);
    setBusy(true);
    setOutcome(undefined);
    // Two presses are the same as one, so a lost answer asks again.
    const answer = await press()
      .catch(press)
      .catch(() => ({ result: 'failed' }) as const);
    setBusy(false);
    if (answer.result === 'done') {
      setWarning(false);
      setDone(true);
      onChanged();
    } else if (answer.result === 'session-changed') {
      setOutcome({ result: 'failed' });
      onSessionChanged();
    } else {
      setOutcome(answer);
      if (!NOTHING_NEW.includes(answer.result)) {
        onChanged();
      }
    }
  }

  if (all.length === 0 && !isWaiting && !isDone && !outcome) {
    return null;
  }
  const problem =
    !outcome || isLooking || (outcome.result === 'additions-running' && additions.isWarned)
      ? undefined
      : outcome.result === 'limit'
        ? limitText(outcome)
        : outcome.result === 'additions-running'
          ? t('more.additionsOver')
          : outcome.result === 'files-changed' ||
              outcome.result === 'message-missing' ||
              outcome.result === 'message-too-long'
            ? t('sending.refused.failed')
            : t(`sending.refused.${outcome.result}`);
  return (
    <section className="grid w-full grid-cols-1 gap-3 wrap-anywhere">
      <h2 className="text-lg font-bold">{t('wrong.laterTitle')}</h2>
      {all.map(({ round, at, files, deletedOn }, index) => (
        <p key={`${String(round)} ${String(index)}`}>
          {t('wrong.later', {
            count: files,
            day: dayText(at),
            deletedOn: longDate(deletedOn, i18n.language),
          })}
        </p>
      ))}
      <News takesFocus text={isDone ? t('wrong.askDone', { practice: name }) : undefined} />
      <Problem takesFocus text={problem} />
      {(isDone || outcome) && reload === 'failed' && (
        <>
          <Problem text={t('sending.notLoaded')} />
          <TextButton label={t('sending.again')} onClick={onChanged} />
        </>
      )}
      {isWaiting && !isDone && (
        <>
          <p className="font-semibold">{t('wrong.waiting', { practice: name })}</p>
          {moreFiles && (
            <MissingForOne
              practice={practice}
              email={email}
              request={request}
              reasons={moreFiles.missing}
            />
          )}
          {address !== undefined && (
            <>
              <p>{t('more.before', { address })}</p>
              {moreFiles?.lastTime && <p>{t('more.lastTime')}</p>}
              <EndsAdding request={request} />
              {isWarning && additions.isWarned ? (
                <AdditionsWarning
                  newLinkFor={request.oldPractice.name}
                  busy={busy || isLooking}
                  isLooking={additions.sentAt === undefined}
                  onWait={() => {
                    setWarning(false);
                  }}
                  onGoOn={() => void ask(address)}
                />
              ) : (
                <div className="justify-self-start">
                  <MainButton
                    label={busy ? t('more.busy') : t('wrong.ask', { practice: name })}
                    busy={busy || isLooking}
                    onClick={() => void ask(address)}
                  />
                </div>
              )}
            </>
          )}
        </>
      )}
    </section>
  );
}
