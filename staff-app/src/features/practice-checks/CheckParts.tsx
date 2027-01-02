import { useContext, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import {
  findChecks,
  recordAbn,
  recordCall,
  recordListing,
  type CheckKind,
  type CheckProblem,
  type CheckResult,
  type PracticeChecks,
  type RecordedCheck,
  type WrongCheck,
} from '../../api/practiceChecks';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { dateOf, timeOf, TimeZone } from '../../shared/times';
import { AbnForm } from './AbnForm';
import { CallForm } from './CallForm';
import { DetailsNow } from './DetailsNow';
import { personLabel } from './form';
import { ListingForm } from './ListingForm';

interface CheckPartsProps {
  practice: string;
  now: PracticeChecks;
  onChanged: (now: PracticeChecks) => void;
  onSessionChanged: () => void;
}

const KINDS = ['ABN', 'LISTING', 'CALL'] as const;

/** What came of the last press, at the check that it was about. */
interface Told {
  kind: CheckKind;
  news?: string;
  problem?: string;
  wrong?: WrongCheck[];
}

/** The details, and the three checks of them. Only one is sent at a time, so answers can't overlap. */
export function CheckParts({ practice, now, onChanged, onSessionChanged }: CheckPartsProps) {
  const { t } = useTranslation();
  // Recorded checks whose form is open all the same.
  const [correcting, setCorrecting] = useState<CheckKind[]>([]);
  const [told, setTold] = useState<Told>();
  const [busy, setBusy] = useState<CheckKind>();

  const isComplete = now.missing.length === 0;
  const checkOf = (kind: CheckKind) => now.checks.find((one) => one.kind === kind);
  // One that is there can be corrected, whatever else is missing.
  const isOpen = (kind: CheckKind) => (checkOf(kind) ? correcting.includes(kind) : isComplete);

  /** Every other form stays open, also when somebody else recorded that check meanwhile. */
  function show(next: PracticeChecks, recorded?: CheckKind) {
    setCorrecting(KINDS.filter((kind) => kind !== recorded && isOpen(kind)));
    onChanged(next);
  }

  async function record(kind: CheckKind, answering: Promise<CheckResult>) {
    setBusy(kind);
    setTold(undefined);
    const answer = await answering.catch(() => undefined);
    switch (answer?.result) {
      case 'session-changed':
        onSessionChanged();
        return;
      case 'done':
        show(answer.now, kind);
        setTold({
          kind,
          news: t(answer.now.check === 'CHECKED' ? 'checks.allRecorded' : 'checks.recorded'),
        });
        break;
      case 'wrong':
        setTold({ kind, wrong: answer.wrong });
        break;
      case 'refused':
        if (!(await showChanges(kind, answer.reason))) {
          return;
        }
        break;
      case undefined:
        setTold({ kind, problem: t('checks.problem') });
    }
    setBusy(undefined);
  }

  /** False when the session has ended. */
  async function showChanges(kind: CheckKind, reason: CheckProblem): Promise<boolean> {
    const found = await findChecks(practice, AbortSignal.timeout(20_000)).catch(() => undefined);
    if (found === 'session-changed') {
      onSessionChanged();
      return false;
    }
    const isShown = found !== undefined && found !== 'not-found';
    if (isShown) {
      show(found);
    }
    setTold({
      kind,
      problem: `${t(`checks.${reason}`)} ${t(isShown ? 'checks.shownNow' : 'checks.notShown')}`,
    });
    return true;
  }

  const wrongOf = (kind: CheckKind) => (told?.kind === kind ? (told.wrong ?? []) : []);
  const forms = {
    ABN: (check: RecordedCheck | undefined) => (
      <AbnForm
        now={now}
        check={check}
        wrong={wrongOf('ABN')}
        busy={busy !== undefined}
        onSend={(typed) => void record('ABN', recordAbn(practice, now, typed))}
      />
    ),
    LISTING: (check: RecordedCheck | undefined) => (
      <ListingForm
        now={now}
        check={check}
        wrong={wrongOf('LISTING')}
        busy={busy !== undefined}
        onSend={(typed) => void record('LISTING', recordListing(practice, now, typed))}
      />
    ),
    CALL: (check: RecordedCheck | undefined) => (
      <CallForm
        now={now}
        check={check}
        wrong={wrongOf('CALL')}
        busy={busy !== undefined}
        onSend={(typed) => void record('CALL', recordCall(practice, now, typed))}
      />
    ),
  };
  return (
    <>
      <p className="font-semibold wrap-anywhere">{now.details.name}</p>
      <DetailsNow now={now} />
      {KINDS.map((kind) => {
        const check = checkOf(kind);
        const about = told?.kind === kind ? told : undefined;
        return (
          <section key={kind} className="grid gap-4 border-t border-line pt-5">
            <h2 className="font-bold">{t(`checks.title.${kind}`)}</h2>
            <Problem takesFocus text={about?.problem} />
            <News takesFocus text={about?.news} />
            {check && (
              <Recorded check={check}>
                <Finding check={check} now={now} />
              </Recorded>
            )}
            {isOpen(kind) && forms[kind](check)}
            {check && (
              <TextButton
                label={t(isOpen(kind) ? `checks.close.${kind}` : `checks.correct.${kind}`)}
                busy={busy !== undefined}
                onClick={() => {
                  setTold(undefined);
                  setCorrecting(
                    isOpen(kind) ? correcting.filter((one) => one !== kind) : [...correcting, kind],
                  );
                }}
              />
            )}
          </section>
        );
      })}
    </>
  );
}

function Recorded({ check, children }: { check: RecordedCheck; children: ReactNode }) {
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  return (
    <div className="grid gap-1 rounded-xl border border-line px-4 py-3">
      <p className="font-semibold wrap-anywhere">
        {t('checks.by', {
          by: check.by,
          date: dateOf(check.at, i18n.language, timeZone),
          time: timeOf(check.at, i18n.language, timeZone),
        })}
      </p>
      {children}
    </div>
  );
}

/** What the check found. */
function Finding({ check, now }: { check: RecordedCheck; now: PracticeChecks }) {
  const { t } = useTranslation();
  const { registerName, listing, practiceAdmin } = check;
  if (registerName) {
    return <p className="wrap-anywhere">{t('checks.foundName', { name: registerName })}</p>;
  }
  if (listing) {
    // Only an address of the web, so that a press can't start anything else.
    return listing.startsWith('https://') ? (
      <a
        href={listing}
        target="_blank"
        rel="noopener noreferrer"
        className="justify-self-start rounded py-1 text-act underline wrap-anywhere"
      >
        {t('checks.openListing', { address: listing })}
      </a>
    ) : null;
  }
  return practiceAdmin ? (
    <p className="wrap-anywhere">
      {t('checks.foundPerson', {
        name: personLabel(practiceAdmin),
        address: now.details.replyInbox,
      })}
    </p>
  ) : null;
}
