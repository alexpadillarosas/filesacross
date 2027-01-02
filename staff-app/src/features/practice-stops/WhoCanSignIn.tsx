import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { listPeople, type Person } from '../../api/people';
import { LINK } from '../../shared/link';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';

interface WhoCanSignInProps {
  practice: string;
  /** Whether somebody can answer now, because they see all of them. */
  onShown: () => void;
  onSessionChanged: () => void;
}

/** Everybody who gets in again, and every open invitation, before a suspension ends. */
export function WhoCanSignIn({ practice, onShown, onSessionChanged }: WhoCanSignInProps) {
  const { t } = useTranslation();
  const [people, setPeople] = useState<Person[]>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);
  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await listPeople({ practice, own: false }, signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (typeof answer === 'object') {
        setPeople(answer.people);
        onShown();
        return;
      }
      setFailed(true);
      if (answer === 'session-changed') {
        onSessionChanged();
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onShown, onSessionChanged]);
  return (
    <section className="grid gap-2">
      <h3 className="font-semibold">{t('stops.whoGetsIn')}</h3>
      {people ? (
        <>
          {people.length === 0 && <p>{t('people.empty')}</p>}
          <ul className="grid list-disc gap-1 pl-5">
            {people.map((person) => (
              <li key={person.id} className="wrap-anywhere">
                {t(`stops.person.${person.state}`, {
                  name: person.name ?? person.email,
                  role: t(`people.role.${person.role}`),
                })}
              </li>
            ))}
          </ul>
          <p>{t('stops.resetHelp')}</p>
          <Link to={`/people/${practice}`} className={LINK}>
            {t('stops.toPeople')}
          </Link>
        </>
      ) : (
        <>
          <p aria-live="polite">{!failed && t('people.loading')}</p>
          <Problem text={failed ? t('people.loadFailed') : undefined} />
          {failed && (
            <TextButton
              label={t('people.again')}
              onClick={() => {
                setFailed(false);
                setTries(tries + 1);
              }}
            />
          )}
        </>
      )}
    </section>
  );
}
