import { useCallback, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { QrCode } from '../../shared/QrCode';
import { useLimitText } from '../../shared/useLimitText';
import { useTabletForm } from './useTabletForm';

interface TabletFormProps {
  practice: string;
  pack: string;
  email: string;
  onSessionChanged: () => void;
  /** Says whether the focus was in here. */
  onSigned: (hadFocus: boolean) => void;
}

/** The Patient reads the form on the practice's tablet, which needs nobody signed in. */
export function TabletForm(props: TabletFormProps) {
  const { practice, pack, email, onSessionChanged, onSigned } = props;
  const { t, i18n } = useTranslation();
  const limitText = useLimitText('tablet.limit');
  const here = useRef<HTMLElement>(null);
  const tellSigned = useCallback(() => {
    onSigned(here.current?.contains(document.activeElement) ?? false);
  }, [onSigned]);
  const form = useTabletForm(practice, pack, email, onSessionChanged, tellSigned);
  const { progress, code } = form;
  // What was pressed comes first.
  const problem = form.problem ?? form.stopped;
  // Never a code, also when the server knows something that this page doesn't know yet.
  const stage = progress && code === undefined ? `tablet.stage.${progress.stage}` : '';
  const correction = progress?.correction && `tablet.correction.${progress.correction}`;
  const isLive = progress?.stage === 'OPENED' || progress?.stage === 'READING';
  return (
    <section ref={here} className="grid justify-items-start gap-3">
      <h2 className="text-lg font-bold">{t('tablet.title')}</h2>
      {correction && (
        <div className="grid gap-1 rounded-xl bg-needbg px-4 py-3 text-need">
          <p className="font-semibold">{t('tablet.needsCorrecting')}</p>
          <p>
            {i18n.exists(correction)
              ? t(correction as 'tablet.correction.NAME')
              : t('tablet.correction.SOMETHING_ELSE')}
          </p>
          <Link to={`/prepare/${pack}`} className="justify-self-start rounded py-1 underline">
            {t('tablet.correct')}
          </Link>
        </div>
      )}
      <p aria-live="polite">
        {code
          ? t('tablet.scan')
          : i18n.exists(stage)
            ? t(stage as 'tablet.stage.OPENED')
            : undefined}
      </p>
      <p aria-live="polite" className={form.isOld ? 'text-need' : 'sr-only'}>
        {form.isOld && t('tablet.old')}
      </p>
      {code && (
        <>
          <QrCode text={code.address} label={t('tablet.code')} />
          <p>{t('tablet.left', { count: form.minutesLeft })}</p>
        </>
      )}
      <p className="text-soft">{t(isLive ? 'tablet.ends' : 'tablet.help')}</p>
      <div>
        <MainButton
          label={t(form.busy ? 'tablet.busy' : code || isLive ? 'tablet.another' : 'tablet.show')}
          busy={form.busy}
          onClick={form.show}
        />
      </div>
      <Problem
        text={
          problem &&
          (problem.result === 'limit' ? limitText(problem) : t(`tablet.refused.${problem.result}`))
        }
      />
    </section>
  );
}
