import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  findEarlierEmailWords,
  type EarlierEmailWordings,
  type EmailTemplate,
  type EmailText,
} from '../../api/emailWords';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';

interface EarlierEmailsProps {
  template: EmailTemplate;
  standard: EmailText;
  /** It only fills in the form. */
  onUse: (text: EmailText) => void;
  onSessionChanged: () => void;
}

/** Who changed the words when, and a way back to each version. */
export function EarlierEmails(props: EarlierEmailsProps) {
  const { template, standard, onUse, onSessionChanged } = props;
  const { t } = useTranslation();
  const momentText = useMomentText();
  const [found, setFound] = useState<EarlierEmailWordings>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findEarlierEmailWords(template, signal).catch(() => undefined);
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
  }, [template, tries, onSessionChanged]);

  const versions = found?.versions;
  return (
    <section className="grid gap-2">
      <h3 className="font-semibold">{t('emailWords.earlier')}</h3>
      <p aria-live="polite" className="text-sm text-soft">
        {failed
          ? t('emailWords.earlierFailed')
          : !versions
            ? t('emailWords.earlierLoading')
            : versions.length === 0 && t('emailWords.earlierNone')}
      </p>
      {failed && (
        <TextButton
          label={t('emailWords.again')}
          onClick={() => {
            setFailed(false);
            setTries(tries + 1);
          }}
        />
      )}
      {versions && versions.length > 0 && (
        <ul className="grid gap-3">
          {versions.map(({ version, at, by, subject, body }) => (
            <li key={version} className="grid gap-1 border-t border-line pt-2">
              <p className="text-sm text-soft">
                {t('emailWords.earlierFrom', {
                  version,
                  moment: momentText(at),
                  by: by ?? t('emailWords.somebody'),
                })}
              </p>
              <p>{subject ?? t('emailWords.isStandard')}</p>
              {body != null && (
                <details>
                  <summary className="cursor-pointer text-act underline">
                    {t('emailWords.showText', { version })}
                  </summary>
                  <p className="whitespace-pre-line">{body}</p>
                </details>
              )}
              <TextButton
                label={t('emailWords.useAgain', { version })}
                onClick={() => {
                  // Without words, that version follows the standard ones.
                  onUse(subject == null || body == null ? standard : { subject, body });
                }}
              />
            </li>
          ))}
        </ul>
      )}
      {found?.more && <p className="text-sm text-soft">{t('emailWords.earlierMore')}</p>}
    </section>
  );
}
