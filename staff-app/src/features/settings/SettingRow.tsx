import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Detail } from '../../shared/Detail';
import { News } from '../../shared/News';
import { TextButton } from '../../shared/TextButton';
import { ChangeSetting, type SettingRowProps } from './ChangeSetting';
import { useSettingText } from './useSettingText';
import { isFixed } from './values';

/** One setting, with what it does, its value, where that comes from and its range. */
export function SettingRow(props: SettingRowProps) {
  const { practice, now, onChanged, onSaved } = props;
  const { t } = useTranslation();
  const { valueText, rangeText } = useSettingText();
  const [isOpen, setOpen] = useState(false);
  /** Its button is there again, and gets the focus back. */
  const [isKept, setKept] = useState(false);
  const [news, setNews] = useState<string>();
  const { setting, unit } = now;
  const name = t(`limits.name.${setting}`);
  return (
    <>
      <h3 className="font-bold">{name}</h3>
      <p>{t(`limits.about.${setting}`)}</p>
      <dl className="grid gap-2">
        <Detail label={t('limits.now')}>{valueText(now, now.value)}</Detail>
        <Detail label={t('limits.from')}>{t(`limits.source.${now.source}`)}</Detail>
        {!isFixed(now) && unit !== 'CHOICE' && (
          <Detail label={t('limits.range')}>{rangeText(now)}</Detail>
        )}
      </dl>
      {practice === undefined && now.ofPractices && (
        <p className="text-sm text-soft">{t('limits.ofPractices')}</p>
      )}
      <News takesFocus text={news} />
      {isFixed(now) ? (
        <p className="text-sm text-soft">{t('limits.fixed')}</p>
      ) : isOpen ? (
        <ChangeSetting
          {...props}
          name={name}
          onSaved={(saved, everywhere) => {
            onChanged(saved);
            setNews(
              t(everywhere ? 'limits.saved' : 'limits.savedLater', {
                value: valueText(saved, saved.value),
              }),
            );
            setKept(false);
            setOpen(false);
            onSaved();
          }}
          onClose={() => {
            setKept(true);
            setOpen(false);
          }}
        />
      ) : (
        <TextButton
          label={t('limits.change', { name })}
          startsWithFocus={isKept}
          onClick={() => {
            setNews(undefined);
            setOpen(true);
          }}
        />
      )}
    </>
  );
}
