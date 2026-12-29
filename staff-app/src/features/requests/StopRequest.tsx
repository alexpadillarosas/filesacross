import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  endRequest,
  type CloseChoice,
  type Ending,
  type StopResult,
  type WrongClosing,
} from '../../api/requestStops';
import type { OpenedRequest } from '../../api/requests';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { StopQuestion } from './StopQuestion';
import type { Reload } from './WhoSigned';

interface StopRequestProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

type Kind = Ending['kind'];

const KINDS: readonly Kind[] = ['withdraw', 'close'];

type Refusal =
  Exclude<StopResult, { result: 'done' | 'wrong' | 'session-changed' }>['result'] | 'failed';

/** After these, the same question can be answered again as it is. */
const CAN_REPEAT: readonly Refusal[] = ['failed', 'temporarily-unavailable'];

/** Two ways to end a Request that wasn't sent or was refused, each with its question first. */
export function StopRequest(props: StopRequestProps) {
  const { practice, email, request, onChanged, reload, onSessionChanged } = props;
  const { t } = useTranslation();
  /** With the Request as it was then: whoever answers has read about that one. */
  const [asked, setAsked] = useState<{ kind: Kind; about: OpenedRequest }>();
  /** Its button is there again, and gets the focus back. */
  const [kept, setKept] = useState<Kind>();
  const [choice, setChoice] = useState<CloseChoice | ''>('');
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [wrong, setWrong] = useState<WrongClosing>();
  const [refusal, setRefusal] = useState<Refusal>();
  const [done, setDone] = useState<Kind>();

  async function end(kind: Kind, about: OpenedRequest) {
    const { id, status } = about;
    if (!status) {
      return;
    }
    setBusy(true);
    setWrong(undefined);
    setRefusal(undefined);
    const ending = kind === 'withdraw' ? { kind } : { kind, choice, note };
    const answer = await endRequest(practice, id, email, status, ending).catch(
      () => ({ result: 'failed' }) as const,
    );
    setBusy(false);
    switch (answer.result) {
      case 'done':
        setDone(kind);
        setAsked(undefined);
        onChanged();
        break;
      case 'wrong':
        setWrong(answer.why);
        break;
      case 'session-changed':
        setRefusal('failed');
        onSessionChanged();
        break;
      default:
        setRefusal(answer.result);
        if (!CAN_REPEAT.includes(answer.result)) {
          // What the question said may not be true any more. What was typed stays.
          setAsked(undefined);
          onChanged();
        }
    }
  }

  const { stop } = request;
  if (!asked && !stop && !done && !refusal) {
    return null;
  }
  return (
    <section className="grid justify-items-start gap-3">
      <News takesFocus text={done && t(`stop.done.${done}`)} />
      {asked ? (
        <StopQuestion
          kind={asked.kind}
          request={asked.about}
          choice={choice}
          note={note}
          wrong={wrong}
          problem={refusal && t(`stop.refused.${refusal}`)}
          busy={busy}
          onChoice={(value) => {
            setChoice(value);
            setWrong(undefined);
          }}
          onNote={setNote}
          onEnd={() => void end(asked.kind, asked.about)}
          onKeep={() => {
            setKept(asked.kind);
            setAsked(undefined);
            setWrong(undefined);
            setRefusal(undefined);
          }}
        />
      ) : (
        <>
          <Problem takesFocus text={refusal && t(`stop.refused.${refusal}`)} />
          {(done ?? refusal) && reload === 'failed' && (
            <>
              <Problem text={t('stop.notLoaded')} />
              <TextButton label={t('stop.again')} onClick={onChanged} />
            </>
          )}
          {stop && !done && (
            <>
              <h2 className="text-lg font-bold">{t('stop.title')}</h2>
              <p className="text-soft">
                {t(request.status === 'REFUSED' ? 'stop.helpRefused' : 'stop.help')}
              </p>
              {KINDS.map((kind) => (
                <TextButton
                  key={kind}
                  label={t(`stop.${kind}`)}
                  startsWithFocus={kept === kind}
                  onClick={() => {
                    setAsked({ kind, about: request });
                    setKept(undefined);
                    setRefusal(undefined);
                  }}
                />
              ))}
            </>
          )}
        </>
      )}
    </section>
  );
}
