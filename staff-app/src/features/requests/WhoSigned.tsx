import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { recordPaperSignerCheck } from '../../api/paperForms';
import {
  recordSignerCheck,
  type SignedForm,
  type SignerCheck,
  type SignerCheckResult,
} from '../../api/signedForms';
import { Detail } from '../../shared/Detail';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextArea } from '../../shared/TextArea';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { SIGNER_CHECK } from './places';

/** How it went to load what the server knows now. Nothing when what is there is the newest. */
export type Reload = 'loading' | 'failed' | undefined;

interface WhoSignedProps {
  practice: string;
  pack: string;
  /** Of whoever is signed in. */
  email: string;
  signed: Pick<SignedForm, 'helper' | 'signer' | 'check' | 'canCheck'>;
  /** The only Request that was signed like this, when that was on paper. */
  onPaper?: string;
  /** Then there is nothing to check any more. */
  isEnded: boolean;
  /** What the server has just recorded. */
  onChecked: (now: SignerCheck) => void;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

/** Whoever helped the Patient, or signed for them and must be checked. Nothing for the Patient alone. */
export function WhoSigned(props: WhoSignedProps) {
  const { signed } = props;
  const { t, i18n } = useTranslation();
  const { helper, signer } = signed;
  if (!helper && !signer) {
    return null;
  }
  const authority = signer && `signer.authority.${signer.authority}`;
  const ownWords = signer?.words;
  return (
    <section className="grid gap-3">
      <h2 id={SIGNER_CHECK} tabIndex={-1} className="text-lg font-bold">
        {t(signer ? 'signer.title' : 'signer.helpTitle')}
      </h2>
      <dl className="grid gap-3 sm:grid-cols-2 @max-lg/panel:grid-cols-1">
        {helper && <Detail label={t('signer.helper')}>{helper}</Detail>}
        {signer && (
          <>
            <Detail label={t('signer.name')}>{signer.name}</Detail>
            <Detail label={t('signer.as')}>
              {ownWords
                ? t('signer.ownWords', { words: ownWords })
                : i18n.exists(authority ?? '')
                  ? t(authority as 'signer.authority.PARENT')
                  : t('signer.authority.OTHER')}
            </Detail>
            {signer.phone && (
              <Detail label={t('request.field.phone')}>{groupPhone(signer.phone)}</Detail>
            )}
            {signer.email && <Detail label={t('request.field.email')}>{signer.email}</Detail>}
          </>
        )}
      </dl>
      {signer && <Check {...props} />}
    </section>
  );
}

type Outcome =
  | Exclude<SignerCheckResult, { result: 'done' | 'session-changed' | 'limit' }>
  | { result: 'failed' };

/** What Staff saw. It never holds a copy or the number of a document. */
function Check(props: WhoSignedProps) {
  const { practice, pack, email, signed, onPaper, isEnded, reload } = props;
  const { onChecked, onChanged, onSessionChanged } = props;
  const { t } = useTranslation();
  const momentText = useMomentText();
  /** The newest that arrived, because an older one can come late. */
  const [check, setCheck] = useState(signed.check);
  if (signed.check && signed.check.version > (check?.version ?? 0)) {
    setCheck(signed.check);
  }
  /** While somebody types. Whatever arrives meanwhile leaves it as it is. */
  const [typed, setTyped] = useState<string>();
  const [isCorrecting, setCorrecting] = useState(false);
  /** The button to correct it is there again, and gets the focus back. */
  const [hasClosed, setClosed] = useState(false);
  /** Somebody pressed "Try again", which is gone once that went well. */
  const [again, setAgain] = useState(false);
  const [busy, setBusy] = useState(false);
  const [saved, setSaved] = useState(false);
  const [outcome, setOutcome] = useState<Outcome>();
  const canCheck = !isEnded && signed.canCheck;
  const isTyping = canCheck && (typed !== undefined || !check);

  async function record() {
    setBusy(true);
    setOutcome(undefined);
    setSaved(false);
    setAgain(false);
    const answer = await (
      onPaper === undefined
        ? recordSignerCheck(practice, pack, email, check?.version ?? 0, typed ?? '')
        : recordPaperSignerCheck(practice, onPaper, email, check?.version ?? 0, typed ?? '')
    ).catch(() => ({ result: 'failed' }) as const);
    setBusy(false);
    switch (answer.result) {
      case 'done':
        setCheck(answer.shown);
        setTyped(undefined);
        setCorrecting(false);
        setSaved(true);
        onChecked(answer.shown);
        onChanged();
        break;
      case 'session-changed':
        setOutcome({ result: 'failed' });
        onSessionChanged();
        break;
      // Nothing that is recorded is an opening.
      case 'limit':
        setOutcome({ result: 'failed' });
        break;
      default:
        setOutcome(answer);
        if (answer.result !== 'wrong' && answer.result !== 'failed') {
          onChanged();
        }
    }
  }

  const problem =
    outcome && (outcome.result === 'wrong' ? undefined : t(`signer.refused.${outcome.result}`));
  return (
    <>
      {check && (
        <dl>
          <Detail label={t('signer.seen')}>
            {check.seen}
            <span className="block text-sm font-normal text-soft">
              {t('history.when', {
                moment: momentText(check.at),
                who: check.by ?? t('history.actor.PERSON'),
              })}
            </span>
          </Detail>
        </dl>
      )}
      <News takesFocus text={saved ? t('signer.saved') : undefined} />
      <Problem key={again && !reload ? 'newest' : 'first'} takesFocus text={problem} />
      {problem && (
        <>
          <Problem text={reload === 'failed' ? t('signer.notLoaded') : undefined} />
          {(reload === 'failed' || (reload && again)) && (
            <TextButton
              label={t(reload === 'failed' ? 'signer.again' : 'signer.loading')}
              busy={reload === 'loading'}
              onClick={() => {
                setAgain(true);
                onChanged();
              }}
            />
          )}
        </>
      )}
      {canCheck && signed.signer?.isNamedLikePatient && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('signer.sameName')}</p>
      )}
      {isTyping ? (
        <form
          noValidate
          className="grid justify-items-start gap-3"
          onSubmit={(event) => {
            event.preventDefault();
            if (!busy) {
              void record();
            }
          }}
        >
          <TextArea
            label={t('signer.field')}
            help={t('signer.fieldHelp')}
            value={typed ?? ''}
            kept={check?.seen ?? ''}
            readOnly={busy}
            startsWithFocus={isCorrecting}
            onChange={(value) => {
              if (!busy) {
                setTyped(value);
                setSaved(false);
              }
            }}
            problem={outcome?.result === 'wrong' ? t(`signer.wrong.${outcome.why}`) : undefined}
          />
          <div>
            <MainButton label={t(busy ? 'signer.busy' : 'signer.record')} busy={busy} />
          </div>
          {check && (
            <TextButton
              label={t('signer.close')}
              busy={busy}
              onClick={() => {
                setTyped(undefined);
                setCorrecting(false);
                setClosed(true);
                setOutcome(undefined);
              }}
            />
          )}
        </form>
      ) : (
        canCheck &&
        check && (
          <TextButton
            label={t('signer.correct')}
            startsWithFocus={hasClosed}
            onClick={() => {
              setTyped(check.seen);
              setCorrecting(true);
              setClosed(false);
              setSaved(false);
              setOutcome(undefined);
            }}
          />
        )
      )}
    </>
  );
}
