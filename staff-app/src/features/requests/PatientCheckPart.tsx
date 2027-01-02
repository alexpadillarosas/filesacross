import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  recordPatientCheck,
  withdrawPatientCheck,
  type PatientCheck,
  type PatientCheckResult,
  type WrongPatientCheck,
} from '../../api/patientChecks';
import type { SignedForm } from '../../api/signedForms';
import { Choice } from '../../shared/Choice';
import { Detail } from '../../shared/Detail';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { useMomentText } from '../../shared/useMomentText';
import { EmailedTo } from './EmailedTo';
import { PATIENT_CHECK } from './places';
import type { Reload } from './WhoSigned';

interface PatientCheckProps {
  practice: string;
  pack: string;
  /** Of the details that are on the page now. */
  packVersion: number;
  /** Of the Patient, as they are on the page. */
  name: string;
  dateOfBirth: string;
  /** Somebody closed a Request of the pack, because they don't believe that this is the Patient. */
  isNotBelieved: boolean;
  /** Of whoever is signed in. */
  email: string;
  /** The last one, also when it doesn't count any more. */
  check: PatientCheck | undefined;
  /** Not after something was sent, or when everything has ended. */
  canCheck: boolean;
  isSigned: boolean;
  /** Another Request of the form is signed, so that nobody can change it. */
  isFrozen?: boolean;
  /**
   * Of the Signed Form. When it was signed with an emailed link, nobody of the practice saw whoever
   * signed. So what can be chosen depends on whether the Patient was known before.
   */
  signed: SignedForm | undefined;
  /** What the server has just said about it. */
  onChecked: (now: PatientCheck) => void;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

const WAYS = ['PHOTO_ID', 'MATCHED'] as const;
const PLACES = ['PHOTO_ID_IN_PERSON', 'PHOTO_ID_ON_VIDEO_CALL'] as const;
/** For a Patient who wasn't known before. */
const ONLY_PHOTO_ID = ['PHOTO_ID'] as const;
const ANSWERS = ['yes', 'no'] as const;

/** What somebody chose, and nothing in words. */
interface Chosen {
  way: (typeof WAYS)[number] | '';
  place: (typeof PLACES)[number] | '';
  known: (typeof ANSWERS)[number] | '';
  /** What was there at the first choice, because that was compared. */
  seen?: Seen;
}

interface Seen {
  packVersion: number;
  /** Of the check, or 0 for none. */
  version: number;
  name: string;
  dateOfBirth: string;
  isNotBelieved: boolean;
}

/** Whether the page still says what somebody compared. An appointment, for example, doesn't matter. */
const isSame = (one: Seen, now: Seen) =>
  one.name === now.name &&
  one.dateOfBirth === now.dateOfBirth &&
  one.isNotBelieved === now.isNotBelieved;

const NOTHING: Chosen = { way: '', place: '', known: '' };

type Outcome =
  | Exclude<PatientCheckResult, { result: 'done' | 'wrong' | 'session-changed' }>
  | { result: 'failed' };

/**
 * Whether Staff compared the details with a photo ID or the practice's own file, without which nothing
 * is sent. It never asks for a number, a copy or any words.
 */
export function PatientCheckPart(props: PatientCheckProps) {
  const { practice, pack, packVersion, name, dateOfBirth, isNotBelieved, email } = props;
  const { check, canCheck, isSigned, isFrozen = false, signed, reload } = props;
  const { onChecked, onChanged, onSessionChanged } = props;
  const { t } = useTranslation();
  const momentText = useMomentText();
  const limitText = useLimitText('patientCheck.limit');
  /** While somebody chooses. Whatever arrives meanwhile leaves it as it is. */
  const [chosen, setChosen] = useState<Chosen>();
  /** The button to change it is there again, and gets the focus back. */
  const [hasClosed, setClosed] = useState(false);
  /** That button opened the choices, which get the focus. */
  const [hasOpened, setOpened] = useState(false);
  const [busy, setBusy] = useState<'record' | 'withdraw'>();
  /** What this person did, as long as nobody has changed it since then. */
  const [done, setDone] = useState<{ what: 'recorded' | 'withdrawn'; version: number }>();
  const [wrong, setWrong] = useState<WrongPatientCheck>();
  const [outcome, setOutcome] = useState<Outcome>();
  const now: Seen = {
    ...{ packVersion, version: check?.version ?? 0 },
    ...{ name, dateOfBirth, isNotBelieved },
  };
  if (outcome?.result === 'pack-changed' && chosen?.seen && !isSame(chosen.seen, now)) {
    // What was compared isn't what is there now.
    setChosen(undefined);
  }
  const asksKnownFirst = signed?.device === 'EMAIL';
  if (!check && !canCheck && !outcome) {
    return null;
  }
  const counts = check?.state === 'RECORDED';
  const isChoosing = canCheck && (chosen !== undefined || !counts);
  const { way, place, known } = chosen ?? NOTHING;
  const isKnownMissing = asksKnownFirst && known === '';
  /** Only a photo ID is left then, unless the answer comes after the choice. */
  const isStuck = known === 'no' && !asksKnownFirst;

  function choose(part: Partial<Chosen>) {
    if (!busy) {
      setChosen((before) => ({ ...NOTHING, ...before, seen: before?.seen ?? now, ...part }));
      setDone(undefined);
      setWrong(undefined);
    }
  }

  async function send(what: 'record' | 'withdraw') {
    const seen = chosen?.seen ?? now;
    setBusy(what);
    setOutcome(undefined);
    setWrong(undefined);
    setDone(undefined);
    const answer = await (
      what === 'withdraw'
        ? withdrawPatientCheck(practice, pack, email, now.version)
        : recordPatientCheck(practice, pack, email, {
            packVersion: isSame(seen, now) ? packVersion : seen.packVersion,
            version: seen.version,
            kind: way === 'MATCHED' ? way : (way && place) || undefined,
            knownBefore: way === 'MATCHED' && known ? known === 'yes' : undefined,
          })
    ).catch(() => ({ result: 'failed' }) as const);
    setBusy(undefined);
    switch (answer.result) {
      case 'done':
        setChosen(undefined);
        setOpened(false);
        setClosed(false);
        setDone({
          what: what === 'record' ? 'recorded' : 'withdrawn',
          version: answer.shown.version,
        });
        onChecked(answer.shown);
        onChanged();
        break;
      case 'wrong':
        setWrong(answer.why);
        break;
      case 'session-changed':
        setOutcome({ result: 'failed' });
        onSessionChanged();
        break;
      default:
        setOutcome(answer);
        if (answer.result === 'patient-check-changed') {
          // They haven't seen the one that is there now.
          setChosen(undefined);
        }
        if (answer.result !== 'failed' && answer.result !== 'limit') {
          onChanged();
        }
    }
  }

  const knownBefore = (
    <Choice
      label={t('patientCheck.known')}
      value={known}
      startsWithFocus={hasOpened && asksKnownFirst}
      options={ANSWERS.map((value) => ({ value, label: t(`request.${value}`) }))}
      none={t('patientCheck.choose')}
      onChange={(value) => {
        // Another answer can leave other ways.
        choose({ known: value, ...(asksKnownFirst && { way: '', place: '' }) });
      }}
      problem={wrong && known === '' ? t('patientCheck.wrong.KNOWN_MISSING') : undefined}
    />
  );
  const problem =
    outcome &&
    (outcome.result === 'limit' ? limitText(outcome) : t(`patientCheck.refused.${outcome.result}`));
  return (
    <section className="grid justify-items-start gap-3">
      <h2 id={PATIENT_CHECK} tabIndex={-1} className="text-lg font-bold">
        {t('patientCheck.title')}
      </h2>
      <EmailedTo of={signed?.emailedTo} />
      {check &&
        (check.state === 'RECORDED' ? (
          <dl>
            <Detail label={t('patientCheck.how')}>
              {t(`patientCheck.kind.${check.kind}`)}
              <span className="block text-sm font-normal text-soft">
                {t('history.when', {
                  moment: momentText(check.at),
                  who: check.by ?? t('history.actor.PERSON'),
                })}
              </span>
            </Detail>
          </dl>
        ) : (
          <p className="rounded-xl bg-needbg px-4 py-3 text-need">
            {t(`patientCheck.ended.${check.state}`)}
            {canCheck &&
              check.state !== 'WITHDRAWN' &&
              ` ${t(`patientCheck.afterwards.${check.state}`)}`}
          </p>
        ))}
      {isNotBelieved && canCheck && !counts && check?.state !== 'NOT_BELIEVED' && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('patientCheck.notBelieved')}</p>
      )}
      <News
        takesFocus
        text={done && done.version === check?.version ? t(`patientCheck.${done.what}`) : undefined}
      />
      <Problem takesFocus text={problem} />
      {problem && reload === 'failed' && (
        <>
          <Problem text={t('patientCheck.notLoaded')} />
          <TextButton label={t('patientCheck.again')} onClick={onChanged} />
        </>
      )}
      {isChoosing ? (
        <form
          noValidate
          className="grid w-full gap-3"
          onSubmit={(event) => {
            event.preventDefault();
            if (isKnownMissing) {
              // Its place says so. The server only knows that nothing was chosen.
              setWrong('KNOWN_MISSING');
            } else if (!busy && !isStuck) {
              void send('record');
            }
          }}
        >
          <p>{t('patientCheck.help')}</p>
          <p className="text-soft">{t('patientCheck.noNumber')}</p>
          <p className="text-soft">{t('patientCheck.neverByEmail')}</p>
          {asksKnownFirst && knownBefore}
          {!isKnownMissing && (
            <Choice
              label={t('patientCheck.field')}
              value={way}
              startsWithFocus={hasOpened && !asksKnownFirst}
              options={(asksKnownFirst && known === 'no' ? ONLY_PHOTO_ID : WAYS).map((value) => ({
                ...{ value, label: t(`patientCheck.way.${value}`) },
              }))}
              none={t('patientCheck.choose')}
              onChange={(value) => {
                // The answers belong to the way, except the one that came first.
                choose({ way: value, place: '', ...(!asksKnownFirst && { known: '' }) });
              }}
              problem={
                wrong === 'KIND_MISSING' && !way ? t('patientCheck.wrong.KIND_MISSING') : undefined
              }
            />
          )}
          {way === 'PHOTO_ID' && (
            <Choice
              label={t('patientCheck.where')}
              value={place}
              options={PLACES.map((value) => ({ value, label: t(`patientCheck.place.${value}`) }))}
              none={t('patientCheck.choose')}
              onChange={(value) => {
                choose({ place: value });
              }}
              problem={wrong ? t('patientCheck.wrong.PLACE_MISSING') : undefined}
            />
          )}
          {way === 'MATCHED' && !asksKnownFirst && knownBefore}
          <p
            aria-live="polite"
            className={known === 'no' ? 'rounded-xl bg-needbg px-4 py-3 text-need' : 'sr-only'}
          >
            {known === 'no' &&
              t(asksKnownFirst ? 'patientCheck.notKnownBefore' : 'patientCheck.notKnown')}
          </p>
          {!isStuck && (
            <div className="justify-self-start">
              <MainButton
                label={t(busy === 'record' ? 'patientCheck.busy' : 'patientCheck.record')}
                busy={busy !== undefined}
              />
            </div>
          )}
          <p className="text-soft">
            {t(
              isSigned
                ? 'patientCheck.differsSigned'
                : isFrozen
                  ? 'patientCheck.differsWaiting'
                  : 'patientCheck.differs',
            )}
          </p>
          {counts && (
            <TextButton
              label={t('patientCheck.keep')}
              busy={busy !== undefined}
              onClick={() => {
                setChosen(undefined);
                setOpened(false);
                setClosed(true);
                setWrong(undefined);
                setOutcome(undefined);
                if (outcome?.result === 'failed') {
                  // It may be recorded all the same.
                  onChanged();
                }
              }}
            />
          )}
        </form>
      ) : (
        canCheck && (
          <>
            <TextButton
              label={t('patientCheck.change')}
              busy={busy !== undefined}
              startsWithFocus={hasClosed}
              onClick={() => {
                setChosen(NOTHING);
                setOpened(true);
                setClosed(false);
                setDone(undefined);
                setOutcome(undefined);
              }}
            />
            <TextButton
              label={t(busy === 'withdraw' ? 'patientCheck.busy' : 'patientCheck.withdraw')}
              busy={busy !== undefined}
              onClick={() => void send('withdraw')}
            />
          </>
        )
      )}
    </section>
  );
}
