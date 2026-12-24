import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { listPeople, type PeopleOfPractice, type Person } from '../../api/people';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { isProblem } from '../../shared/emailStates';

interface PeopleListProps {
  practice: string;
  onInvite: () => void;
  onOpen: (invitation: Person) => void;
  onSessionChanged: () => void;
}

const LOOKS = {
  JOINED: 'bg-sea text-ink',
  WAITING: 'bg-sea text-ink',
  EXPIRED: 'bg-needbg text-need',
};

/** Everybody of one practice, with the state of each invitation, for the Super Admin. */
export function PeopleList({ practice, onInvite, onOpen, onSessionChanged }: PeopleListProps) {
  const { t } = useTranslation();
  const [found, setFound] = useState<PeopleOfPractice>();
  const [problem, setProblem] = useState<'not-found' | 'load-failed'>();
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await listPeople(practice, signal).catch(() => 'load-failed' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === 'session-changed') {
        onSessionChanged();
      } else if (answer === 'not-found' || answer === 'load-failed') {
        setProblem(answer);
      } else {
        setFound(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  const texts = {
    'not-found': t('people.notFound'),
    'load-failed': t('people.loadFailed'),
  };
  if (!found) {
    return (
      <>
        <p aria-live="polite">{!problem && t('people.loading')}</p>
        <Problem text={problem && texts[problem]} />
        {problem === 'load-failed' && (
          <MainButton
            label={t('people.again')}
            onClick={() => {
              setProblem(undefined);
              setTries(tries + 1);
            }}
          />
        )}
      </>
    );
  }
  return (
    <>
      <p className="font-semibold wrap-anywhere">{found.practiceName}</p>
      {found.people.length === 0 ? (
        <p>{t('people.empty')}</p>
      ) : (
        <ul className="grid gap-3">
          {found.people.map((person) => (
            <li key={person.id} className="grid gap-1 rounded-xl border border-line px-4 py-3">
              <h2 className="font-bold wrap-anywhere">{person.name ?? person.email}</h2>
              <p className="text-sm text-soft wrap-anywhere">{person.email}</p>
              <p className="text-sm">{t(`people.role.${person.role}`)}</p>
              <p
                className={`justify-self-start rounded-lg px-2 py-1 text-sm font-semibold ${LOOKS[person.state]}`}
              >
                {t(`people.state.${person.state}`)}
              </p>
              {person.emailState && (
                <p
                  className={`justify-self-start text-sm ${isProblem(person.emailState) ? 'rounded-lg bg-needbg px-2 py-1 font-semibold text-need' : ''}`}
                >
                  {t(`people.emailState.${person.emailState}`)}
                </p>
              )}
              {person.state !== 'JOINED' && (
                <TextButton
                  label={t('people.change', { name: person.name ?? person.email })}
                  onClick={() => {
                    onOpen(person);
                  }}
                />
              )}
            </li>
          ))}
        </ul>
      )}
      <MainButton label={t('people.invite')} onClick={onInvite} />
    </>
  );
}
