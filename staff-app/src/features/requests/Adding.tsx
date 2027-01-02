import { useId, useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { isolated } from '../../shared/isolated';
import { MainButton } from '../../shared/MainButton';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';

/** A file is missing, and the Old Practice can still add it, or has sent it. Never which. */
export function AddingNews({ request }: { request: OpenedRequest }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const { adding, oldPractice } = request;
  const practice = isolated(oldPractice.name);
  if (adding?.sentAt !== undefined) {
    const moment = momentText(adding.sentAt);
    return <p>{t('adding.sent', { count: adding.files, practice, moment })}</p>;
  }
  return (
    adding?.until !== undefined && (
      <p>{t('adding.until', { practice, day: longDate(adding.until, i18n.language) })}</p>
    )
  );
}

/** Beside everything that closes the link. */
export function EndsAdding({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  return (
    request.adding?.until !== undefined && (
      <p>{t('adding.ends', { practice: isolated(request.oldPractice.name) })}</p>
    )
  );
}

interface AdditionsWarningProps {
  busy: boolean;
  onWait: () => void;
  onGoOn: () => void;
}

/**
 * In the place of the button that would delete what is being checked. To wait is first and has the
 * focus, unless somebody is writing when this comes.
 */
export function AdditionsWarning({ busy, onWait, onGoOn }: AdditionsWarningProps) {
  const { t } = useTranslation();
  const id = useId();
  const here = useRef<HTMLDivElement>(null);
  useLayoutEffect(() => {
    if (!(document.activeElement instanceof HTMLTextAreaElement)) {
      here.current?.querySelector('button')?.focus();
    }
  }, []);
  return (
    <div ref={here} role="group" aria-labelledby={id} className="grid w-full grid-cols-1 gap-3">
      <p id={id} aria-live="polite" className="rounded-xl bg-needbg px-4 py-3 text-need">
        {t('adding.warning')}
      </p>
      <MainButton label={t('adding.wait')} busy={busy} onClick={onWait} />
      <TextButton label={t('adding.goOn')} busy={busy} onClick={onGoOn} />
    </div>
  );
}
