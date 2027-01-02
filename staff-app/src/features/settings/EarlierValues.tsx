import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  findSettingChanges,
  type SettingChange,
  type SettingChanges,
  type SettingNow,
} from '../../api/settings';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { useSettingText } from './useSettingText';

interface EarlierValuesProps {
  practice: string | undefined;
  now: SettingNow;
  /** It only fills in the form. */
  onUse: (value: number, wasStandard: boolean) => void;
  onSessionChanged: () => void;
}

/** Who changed it when, and a way back to each earlier value. */
export function EarlierValues({ practice, now, onUse, onSessionChanged }: EarlierValuesProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const { valueText } = useSettingText();
  const [found, setFound] = useState<SettingChanges>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);
  const { setting } = now;

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findSettingChanges(practice, setting, signal).catch(() => undefined);
      if (closed.signal.aborted) {
        return;
      }
      if (typeof answer === 'object') {
        setFound(answer);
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
  }, [practice, setting, tries, onSessionChanged]);

  const changes = found?.changes;
  const own = practice === undefined ? 'PLATFORM' : 'PRACTICE';
  /** Null when only a later version of FilesAcross knows it. */
  const wasOwn = (source: SettingChange['oldSource']) => source == null || source === own;
  /** Also one with the same number, when only one of the two follows the standard value. */
  const isAnother = ({ oldValue, oldSource }: SettingChange) =>
    oldValue !== now.value ||
    (wasOwn(oldSource) ? now.source !== own : now.source === own && oldValue === now.standard);
  const textOf = (value: number, source: SettingChange['oldSource']) =>
    wasOwn(source)
      ? valueText(now, value)
      : t('limits.earlierStandard', { value: valueText(now, value) });
  return (
    <section className="grid gap-2">
      <h4 className="font-semibold">{t('limits.earlier')}</h4>
      <p aria-live="polite" className="text-sm text-soft">
        {failed
          ? t('limits.earlierFailed')
          : !changes
            ? t('limits.earlierLoading')
            : changes.length === 0 && t('limits.earlierNone')}
      </p>
      {failed && (
        <TextButton
          label={t('limits.again')}
          onClick={() => {
            setFailed(false);
            setTries(tries + 1);
          }}
        />
      )}
      {changes && changes.length > 0 && (
        <ul className="grid gap-3">
          {changes.map((change) => {
            const { id, at, by, support, oldValue, newValue, oldSource, newSource, openWork } =
              change;
            return (
              <li key={id} className="grid gap-1 border-t border-line pt-2 wrap-anywhere">
                <p className="text-sm text-soft">
                  {t('limits.earlierFrom', {
                    moment: momentText(at),
                    by: support ? t('changes.by.SUPPORT') : (by ?? t('limits.somebody')),
                  })}
                </p>
                <p>
                  {t('limits.earlierChange', {
                    before: textOf(oldValue, oldSource),
                    after: textOf(newValue, newSource),
                  })}
                </p>
                {openWork && <p className="text-sm">{t('limits.earlierOpen')}</p>}
                {isAnother(change) && (
                  <TextButton
                    label={t('limits.useAgain', { value: valueText(now, oldValue) })}
                    onClick={() => {
                      onUse(oldValue, !wasOwn(oldSource));
                    }}
                  />
                )}
              </li>
            );
          })}
        </ul>
      )}
      {found?.more && <p className="text-sm text-soft">{t('limits.earlierMore')}</p>}
    </section>
  );
}
