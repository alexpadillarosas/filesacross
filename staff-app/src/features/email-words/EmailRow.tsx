import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Detail } from '../../shared/Detail';
import { News } from '../../shared/News';
import { TextButton } from '../../shared/TextButton';
import { ChangeEmail, type EmailRowProps } from './ChangeEmail';

/** One kind of email, with who reads it and whose words it has. */
export function EmailRow(props: EmailRowProps) {
  const { now, onChanged } = props;
  const { t } = useTranslation();
  const [isOpen, setOpen] = useState(false);
  /** Its button is there again, and gets the focus back. */
  const [isKept, setKept] = useState(false);
  const [news, setNews] = useState<string>();
  const name = t(`emailWords.name.${now.template}`);
  return (
    <>
      <h2 className="font-bold">{name}</h2>
      <dl className="grid gap-2">
        <Detail label={t('emailWords.readers')}>{t(`emailWords.audience.${now.audience}`)}</Detail>
        <Detail label={t('emailWords.subjectNow')}>{now.subject}</Detail>
        <Detail label={t('emailWords.words')}>
          {t(now.standard ? 'emailWords.isStandard' : 'emailWords.isChosen')}
        </Detail>
      </dl>
      {!now.fits && <p className="text-sm text-soft">{t('emailWords.fitsNoMore')}</p>}
      <News takesFocus text={news} />
      {isOpen ? (
        <ChangeEmail
          {...props}
          name={name}
          onSaved={(saved) => {
            onChanged(saved);
            setNews(t('emailWords.saved'));
            setKept(false);
            setOpen(false);
          }}
          onClose={() => {
            setKept(true);
            setOpen(false);
          }}
        />
      ) : (
        <TextButton
          label={t('emailWords.change', { name })}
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
