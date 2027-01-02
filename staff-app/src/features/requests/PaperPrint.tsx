import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { printForm, type PrintResult } from '../../api/paperForms';
import { LINK } from '../../shared/link';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { PaperSheets } from './PaperSheets';

interface PaperPrintProps {
  practice: string;
  request: string;
  /** Of whoever is signed in. */
  email: string;
  onSessionChanged: () => void;
}

/** The form of one Old Practice, to look at first and then to print. Each has a page of its own. */
export function PaperPrint({ practice, request, email, onSessionChanged }: PaperPrintProps) {
  const { t } = useTranslation();
  const limitText = useLimitText('requests.limit');
  const [found, setFound] = useState<
    Exclude<PrintResult, { result: 'session-changed' }> | { result: 'failed' }
  >();
  const [tries, setTries] = useState(0);
  /** Each time that it is asked for is recorded, so only once for each page. */
  const tell = useRef(onSessionChanged);
  useEffect(() => {
    tell.current = onSessionChanged;
  }, [onSessionChanged]);
  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const answer = await printForm(practice, request, email, closed.signal).catch(
        () => ({ result: 'failed' }) as const,
      );
      if (closed.signal.aborted) {
        return;
      }
      if (answer.result === 'session-changed') {
        setFound({ result: 'failed' });
        tell.current();
      } else {
        setFound(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, request, email, tries]);

  const paper = found?.result === 'done' ? found.shown : undefined;
  return (
    <>
      <p aria-live="polite" className={found ? 'sr-only' : undefined}>
        {!found && t('paper.printing')}
      </p>
      <Problem
        text={
          !found || found.result === 'done'
            ? undefined
            : found.result === 'limit'
              ? limitText(found)
              : t(`paper.notPrinted.${found.result}`)
        }
      />
      {found?.result === 'failed' && (
        <TextButton
          label={t('directory.again')}
          onClick={() => {
            setFound(undefined);
            setTries(tries + 1);
          }}
        />
      )}
      {paper && (
        <div className="grid gap-4 print:hidden">
          {paper.of > 1 && <p>{t('paper.place', { place: paper.place, of: paper.of })}</p>}
          <MainButton
            label={t('paper.print')}
            onClick={() => {
              window.print();
            }}
          />
          <p className="wrap-anywhere">{t('paper.only', { practice: paper.oldPractice })}</p>
          {paper.next && (
            <Link to={`/requests/${paper.next}/form`} className={LINK}>
              {t('paper.next')}
            </Link>
          )}
        </div>
      )}
      {paper && <PaperSheets paper={paper} />}
      <Link to={`/requests/${request}`} className={`${LINK} print:hidden`}>
        {t('paper.toRequest')}
      </Link>
    </>
  );
}
