import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findEmailWords, type EmailWording } from '../../api/emailWords';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { EmailRow } from './EmailRow';

interface EmailListProps {
  /** Of whoever is signed in. */
  email: string;
  onSessionChanged: () => void;
}

/** Every kind of email that the server gives. */
export function EmailList({ email, onSessionChanged }: EmailListProps) {
  const { t } = useTranslation();
  const [emails, setEmails] = useState<EmailWording[]>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findEmailWords(signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (typeof answer === 'object') {
        setEmails(answer);
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else {
        setFailed(true);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [tries, onSessionChanged]);

  if (!emails) {
    return (
      <>
        <p aria-live="polite">{!failed && t('emailWords.loading')}</p>
        <Problem text={failed ? t('emailWords.loadFailed') : undefined} />
        {failed && (
          <MainButton
            label={t('emailWords.again')}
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
      <p>{t('emailWords.help')}</p>
      <ul className="grid gap-3">
        {emails.map((now) => (
          <li
            key={now.template}
            className="grid gap-3 rounded-xl border border-line px-4 py-3 wrap-anywhere"
          >
            <EmailRow
              email={email}
              now={now}
              onChanged={(next) => {
                setEmails((shown) =>
                  shown?.map((one) => (one.template === next.template ? next : one)),
                );
              }}
              onSessionChanged={onSessionChanged}
            />
          </li>
        ))}
      </ul>
    </>
  );
}
