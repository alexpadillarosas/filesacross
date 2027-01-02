import { useEffect, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { Standing } from '../../api/practiceChecks';
import { findDetails, type PracticeDetails } from '../../api/practiceDetails';
import { groupAbn } from '../../shared/abn';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { Stopped } from '../../shared/Stopped';
import { Checklist } from './Checklist';
import { DetailsPart } from './DetailsPart';
import { ReplyInboxPart } from './ReplyInboxPart';

interface PracticeSettingsProps {
  practice: string;
  /** Only while the Super Admin acts in it. */
  helped?: 'active' | 'suspended';
  /** The one of the practice, as soon as it is known here. */
  onTimeZone: (timeZone: string) => void;
  /** The palette of the practice can be the one of this person. Only the server decides it. */
  onSaved: () => void;
  onSessionChanged: () => void;
  /** Nothing while it isn't known. */
  isPublicPageOn: boolean | undefined;
  /** The section about the public page. What it is given changes when that can have changed. */
  publicPage: (round: string) => ReactNode;
}

/** What a practice says about itself, for its Practice Admin. */
export function PracticeSettings(props: PracticeSettingsProps) {
  const { practice, helped, onTimeZone, onSaved, onSessionChanged } = props;
  const { isPublicPageOn, publicPage } = props;
  const { t } = useTranslation();
  // Every answer has everything. Each part keeps its own answers, so that a late one of the other
  // part never hides something newer.
  const [details, setDetails] = useState<PracticeDetails>();
  const [inbox, setInbox] = useState<PracticeDetails>();
  // What the checks say, in the newest answer of all.
  const [check, setCheck] = useState<Standing>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findDetails(practice, signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === undefined) {
        setFailed(true);
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else {
        setDetails(answer);
        setInbox(answer);
        setCheck(answer.check);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  if (!details || !inbox || !check) {
    return (
      <>
        <p aria-live="polite">{!failed && t('settings.loading')}</p>
        <Problem text={failed ? t('settings.loadFailed') : undefined} />
        {failed && (
          <MainButton
            label={t('settings.again')}
            onClick={() => {
              setFailed(false);
              setTries(tries + 1);
            }}
          />
        )}
      </>
    );
  }
  /** Checks can be recorded without a new version, so of two with the same one the later counts. */
  function showCheck(next: Standing) {
    setCheck((shown) => (shown && shown.version > next.version ? shown : next));
  }
  return (
    <>
      <Stopped check={check} />
      {check.checked && <p>{t('settings.checked')}</p>}
      <p className="text-sm text-soft">{t('settings.abn', { abn: groupAbn(details.abn) })}</p>
      <Checklist
        missing={[
          ...details.missing.filter((part) => part !== 'REPLY_INBOX'),
          ...inbox.missing.filter((part) => part === 'REPLY_INBOX'),
        ]}
        isPublicPageOn={isPublicPageOn}
      />
      <hr className="border-line" />
      <DetailsPart
        practice={practice}
        start={details}
        onSaved={(now) => {
          setDetails(now);
          showCheck(now.check);
          // Without one, the server says which one is in use.
          if (now.timeZone) {
            onTimeZone(now.timeZone);
          }
          onSaved();
        }}
        onSessionChanged={onSessionChanged}
      />
      <hr className="border-line" />
      <ReplyInboxPart
        practice={practice}
        {...(helped && { helped })}
        now={inbox}
        onChanged={(now) => {
          setInbox(now);
          showCheck(now.check);
        }}
        onSessionChanged={onSessionChanged}
      />
      <hr className="border-line" />
      {publicPage(`${String(details.version)} ${String(check.version)}`)}
    </>
  );
}
