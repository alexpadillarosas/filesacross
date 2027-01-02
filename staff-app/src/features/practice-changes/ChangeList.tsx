import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  findChanges,
  type ChangesOf,
  type PracticeChange,
  type PracticeChanges,
} from '../../api/practiceChanges';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { useMomentText } from '../../shared/useMomentText';

interface ChangeListProps {
  practice: string;
  of: ChangesOf;
  onSessionChanged: () => void;
}

type Value = PracticeChange['values'][number];

/** Values that have words of their own. One that only a later version knows is shown as it is. */
const WORDS = {
  STATE: 'settings.states',
  TIME_ZONE: 'settings.timeZones',
  PALETTE: 'appearance.palette.name',
  ROLE: 'people.role',
} as const;

function useValueText() {
  const { t } = useTranslation();
  const textOf = (what: Value['what'], value: string | null | undefined): string => {
    if (value == null) {
      return t('changes.nothing');
    }
    if (what === 'PHONE' || what === 'NUMBER_CALLED') {
      return groupPhone(value);
    }
    if (what in WORDS) {
      const words: Partial<Record<string, string>> = t(WORDS[what as keyof typeof WORDS], {
        returnObjects: true,
      });
      return words[value] ?? value;
    }
    return value;
  };
  return ({ what, before, after }: Value): string => {
    // These say what was so at that moment, and nothing was there before.
    if (what === 'NUMBER_CALLED') {
      return t('changes.called', { phone: textOf(what, after) });
    }
    if (what === 'ROLE' && before == null) {
      return t('changes.asRole', { role: textOf(what, after) });
    }
    if (what === 'EMAIL' && before == null) {
      return t('changes.sentTo', { address: textOf(what, after) });
    }
    // A practice chooses it once, and every address stays.
    if (what === 'PUBLIC_PAGE_ADDRESS') {
      return t('changes.publicPage', { address: textOf(what, after) });
    }
    return t('changes.value', {
      what: t(`changes.what.${what}`),
      before: textOf(what, before),
      after: textOf(what, after),
    });
  };
}

/** Who changed what in the details or the accounts of a practice, and when. The newest first. */
export function ChangeList({ practice, of, onSessionChanged }: ChangeListProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const valueText = useValueText();
  const [found, setFound] = useState<PracticeChanges>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findChanges(practice, of, signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === undefined) {
        setFailed(true);
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else {
        setFound(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, of, tries, onSessionChanged]);

  if (!found) {
    return (
      <>
        <p aria-live="polite">{!failed && t('changes.loading')}</p>
        <Problem text={failed ? t('changes.loadFailed') : undefined} />
        {failed && (
          <MainButton
            label={t('changes.again')}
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
      {found.changes.length === 0 ? (
        <p>{t('changes.none')}</p>
      ) : (
        <ul className="grid gap-3">
          {found.changes.map(({ id, kind, at, by, name, about, values }) => (
            <li key={id} className="grid gap-1 border-t border-line pt-2 wrap-anywhere">
              <p className="text-sm text-soft">
                {t('changes.from', {
                  moment: momentText(at),
                  by: by === 'PERSON' ? (name ?? t('changes.somebody')) : t(`changes.by.${by}`),
                })}
              </p>
              <p className="font-semibold">{t(`changes.kind.${kind}`)}</p>
              {about && <p>{t('changes.about', { name: about })}</p>}
              {values.map((value) => (
                <p key={value.what}>{valueText(value)}</p>
              ))}
            </li>
          ))}
        </ul>
      )}
      {found.more && <p className="text-sm text-soft">{t('changes.more')}</p>}
    </>
  );
}
