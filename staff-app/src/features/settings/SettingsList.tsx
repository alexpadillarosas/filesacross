import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findSettings, type SettingNow } from '../../api/settings';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { SettingRow } from './SettingRow';
import { hasWords } from './values';

interface SettingsListProps {
  /** Whose they are. Without one, those of FilesAcross, for the Super Admin. */
  practice?: string;
  /** Of whoever is signed in. */
  email: string;
  /** A session can be shorter now. */
  onSaved: () => void;
  onSessionChanged: () => void;
}

/** Every setting that the server gives, in groups. Nothing here names one that must be there. */
export function SettingsList(props: SettingsListProps) {
  const { practice, email, onSaved, onSessionChanged } = props;
  const { t } = useTranslation();
  const [settings, setSettings] = useState<SettingNow[]>();
  const [failed, setFailed] = useState<'limits.loadFailed' | 'limits.practice-suspended'>();
  const [tries, setTries] = useState(0);
  const [searched, setSearched] = useState('');

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findSettings(practice, signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (typeof answer === 'object') {
        setSettings(answer);
      } else if (answer === 'session-changed') {
        onSessionChanged();
      } else {
        setFailed(answer ? `limits.${answer}` : 'limits.loadFailed');
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, tries, onSessionChanged]);

  if (!settings) {
    return (
      <>
        <p aria-live="polite">{!failed && t('limits.loading')}</p>
        <Problem text={failed && t(failed)} />
        {failed && (
          <MainButton
            label={t('limits.again')}
            onClick={() => {
              setFailed(undefined);
              setTries(tries + 1);
            }}
          />
        )}
      </>
    );
  }
  const isFound = ({ setting, group }: SettingNow) =>
    hasWords(
      [t(`limits.name.${setting}`), t(`limits.about.${setting}`), t(`limits.group.${group}`)].join(
        ' ',
      ),
      searched.trim(),
    );
  const groups = [...new Set(settings.map(({ group }) => group))];
  const count = settings.filter(isFound).length;
  return (
    <>
      <p>{t(practice === undefined ? 'limits.helpAll' : 'limits.help')}</p>
      <search className="grid gap-1">
        <Field
          kind="web"
          label={t('limits.search')}
          help={t('limits.searchHelp')}
          autoComplete="off"
          value={searched}
          onChange={setSearched}
        />
        <p aria-live="polite" className="text-sm text-soft">
          {count === 0 ? t('limits.foundNone') : t('limits.found', { count })}
        </p>
      </search>
      {groups.map((group) => {
        const ofGroup = settings.filter((one) => one.group === group);
        return (
          // Only hidden, so that what somebody typed in it stays.
          <section key={group} hidden={!ofGroup.some(isFound)} className="grid gap-3">
            <h2 className="text-lg font-bold">{t(`limits.group.${group}`)}</h2>
            <ul className="grid gap-3">
              {ofGroup.map((now) => (
                <li
                  key={now.setting}
                  hidden={!isFound(now)}
                  className="grid gap-3 rounded-xl border border-line px-4 py-3"
                >
                  <SettingRow
                    practice={practice}
                    email={email}
                    now={now}
                    all={settings}
                    onChanged={(next) => {
                      setSettings((shown) =>
                        shown?.map((one) => (one.setting === next.setting ? next : one)),
                      );
                    }}
                    onSaved={onSaved}
                    onSessionChanged={onSessionChanged}
                  />
                </li>
              ))}
            </ul>
          </section>
        );
      })}
    </>
  );
}
