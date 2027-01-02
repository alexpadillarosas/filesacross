import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { extendLink, type ExtendResult } from '../../api/sendings';
import { longDate } from '../../shared/dates';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import type { Reload } from './WhoSigned';

interface LinkTimeProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

type Refusal = Exclude<ExtendResult, 'done' | 'session-changed'> | 'failed';

/** After these, the same button can be pressed again. */
const CAN_REPEAT: readonly Refusal[] = ['failed', 'temporarily-unavailable'];

/** What this person reads about the last press, for as long as it is about what the page shows. */
interface Said {
  /** The day until which the link was extended. */
  day?: string;
  /** Otherwise, why not. */
  why?: Refusal | 'repeated';
  /** How the Request stood then. */
  on: OpenedRequest;
  /** Whether the page still loads what this press led to. */
  waits: boolean;
}

const isSame = (one: OpenedRequest, other: OpenedRequest) =>
  one.status === other.status &&
  one.linkTime?.moves === other.linkTime?.moves &&
  one.linkTime?.untilDay === other.linkTime?.untilDay;

/** What is still true of it when the page shows something newer. */
function stillSaid(said: Said, now: OpenedRequest): Said | undefined {
  if (now === said.on || isSame(said.on, now)) {
    return said;
  }
  const isOfPress =
    said.day === undefined ||
    (now.status === said.on.status &&
      now.linkTime?.moves === (said.on.linkTime?.moves ?? 0) + 1 &&
      now.linkTime.untilDay === said.day);
  return said.waits && isOfPress ? { ...said, on: now, waits: false } : undefined;
}

/** How long the link of the Old Practice works, and the way to give it more time. */
export function LinkTime(props: LinkTimeProps) {
  const { practice, email, request, onChanged, reload, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const [busy, setBusy] = useState(false);
  const [said, setSaid] = useState<Said>();
  const still = said && stillSaid(said, request);
  if (still !== said) {
    setSaid(still);
  }
  const extended = still?.day;
  const refusal = still?.why;
  // The server sends null for what there isn't.
  const time = request.linkTime ?? undefined;
  const to = time?.extendedTo ?? undefined;
  const why = time?.why ?? undefined;

  async function extend(moves: number, until: string) {
    setBusy(true);
    // The answer to the press before was lost, so that one can have done it.
    const isRepeat = refusal === 'failed';
    setSaid(undefined);
    const answer = await extendLink(practice, request.id, email, { moves, until }).catch(
      () => 'failed' as const,
    );
    setBusy(false);
    if (answer === 'done') {
      setSaid({ day: until, on: request, waits: true });
      onChanged();
    } else if (answer === 'session-changed') {
      setSaid({ why: 'failed', on: request, waits: false });
      onSessionChanged();
    } else if (CAN_REPEAT.includes(answer)) {
      setSaid({ why: answer, on: request, waits: false });
    } else {
      setSaid({ why: isRepeat ? 'repeated' : answer, on: request, waits: true });
      onChanged();
    }
  }

  if (!time && !extended && !refusal) {
    return null;
  }
  const isWorking = !why || why === 'LONGEST';
  return (
    <section className="grid justify-items-start gap-3">
      <h2 className="text-lg font-bold">{t('linkTime.title')}</h2>
      <News
        takesFocus
        text={extended && t('linkTime.done', { day: longDate(extended, i18n.language) })}
      />
      {time && isWorking && <p>{t('linkTime.until', { moment: momentText(time.until) })}</p>}
      {time?.onHold && <p>{t('linkTime.onHold')}</p>}
      {why && i18n.exists(`linkTime.why.${why}`) && (
        <p>{t(`linkTime.why.${why}`, { day: longDate(time?.untilDay ?? '', i18n.language) })}</p>
      )}
      {time?.last && to && <p>{t('linkTime.last')}</p>}
      <Problem takesFocus text={refusal && t(`linkTime.refused.${refusal}`)} />
      {(extended ?? refusal) && reload === 'failed' && (
        <>
          <Problem text={t('linkTime.notLoaded')} />
          <TextButton label={t('linkTime.again')} onClick={onChanged} />
        </>
      )}
      {time && to && (
        <TextButton
          label={
            busy ? t('linkTime.busy') : t('linkTime.extend', { day: longDate(to, i18n.language) })
          }
          busy={busy}
          onClick={() => void extend(time.moves, to)}
        />
      )}
    </section>
  );
}
