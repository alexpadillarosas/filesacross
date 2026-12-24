import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findDetails, type PracticeDetails } from '../../api/practiceDetails';
import { groupAbn } from '../../shared/abn';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { Checklist } from './Checklist';
import { DetailsPart } from './DetailsPart';
import { ReplyInboxPart } from './ReplyInboxPart';

interface PracticeSettingsProps {
  practice: string;
  /** The one of the practice, as soon as it is known here. */
  onTimeZone: (timeZone: string | undefined) => void;
  onSessionChanged: () => void;
}

/** What a practice says about itself, for its Practice Admin. */
export function PracticeSettings(props: PracticeSettingsProps) {
  const { practice, onTimeZone, onSessionChanged } = props;
  const { t } = useTranslation();
  // Every answer has everything. Each part keeps its own answers, so that a late one of the other
  // part never hides something newer.
  const [details, setDetails] = useState<PracticeDetails>();
  const [inbox, setInbox] = useState<PracticeDetails>();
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
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  if (!details || !inbox) {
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
  return (
    <>
      <p className="text-sm text-soft">{t('settings.abn', { abn: groupAbn(details.abn) })}</p>
      <Checklist
        missing={[
          ...details.missing.filter((part) => part !== 'REPLY_INBOX'),
          ...inbox.missing.filter((part) => part === 'REPLY_INBOX'),
        ]}
      />
      <hr className="border-line" />
      <DetailsPart
        practice={practice}
        start={details}
        onSaved={(now) => {
          setDetails(now);
          onTimeZone(now.timeZone);
        }}
        onSessionChanged={onSessionChanged}
      />
      <hr className="border-line" />
      <ReplyInboxPart
        practice={practice}
        now={inbox}
        onChanged={setInbox}
        onSessionChanged={onSessionChanged}
      />
    </>
  );
}
