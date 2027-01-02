import { useId, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { longDate } from '../../shared/dates';
import { isolated } from '../../shared/isolated';
import { MainButton } from '../../shared/MainButton';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';

/** How many files are missing in what came last. */
const missingIn = ({ adding, received }: OpenedRequest) =>
  adding?.missing ?? (received?.leftOut ?? []).reduce((sum, { count }) => sum + count, 0);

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
  const until = adding?.untilAt
    ? momentText(adding.untilAt)
    : adding?.until && t('adding.day', { day: longDate(adding.until, i18n.language) });
  return (
    <>
      {adding?.lost && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('adding.lost', { practice })}</p>
      )}
      {until !== undefined && (
        <p>
          {t(adding?.stopped ? `adding.stopped.${adding.stopped}` : 'adding.until', {
            ...{ count: missingIn(request), practice, until },
          })}
        </p>
      )}
    </>
  );
}

/** With everything that says that something which was added didn't arrive. */
export function AddingOver({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  const { adding, oldPractice } = request;
  const count = missingIn(request);
  return (
    count > 0 &&
    adding?.until === undefined &&
    adding?.sentAt === undefined && (
      <p>{t('adding.over', { count, practice: isolated(oldPractice.name) })}</p>
    )
  );
}

/** Beside what closes the link for good. */
export function EndsAdding({ request }: { request: OpenedRequest }) {
  const { t } = useTranslation();
  return (
    request.adding?.until !== undefined && (
      <p>
        {t('adding.ends', {
          count: missingIn(request),
          practice: isolated(request.oldPractice.name),
        })}
      </p>
    )
  );
}

/**
 * Whether the page must warn before something that deletes what is being checked. Whoever goes on says
 * so about what was sent at one moment. That stays until an answer, so the warning stays, too.
 *
 * @param isKnown whether the server said that files are being checked, and the page is being loaded
 * @param isSettled whether nothing is being sent or loaded
 */
export function useAdditions(
  adding: OpenedRequest['adding'],
  isKnown: boolean,
  isSettled: boolean,
) {
  const sentAt = adding?.sentAt;
  const [accepted, setAccepted] = useState<string>();
  if (accepted !== undefined && isSettled && accepted !== sentAt) {
    setAccepted(undefined);
  }
  return {
    isWarned: sentAt !== undefined || isKnown || accepted !== undefined,
    /** What the warning is about. Nobody can go on before the page knows it. */
    sentAt: sentAt ?? accepted,
    accept: setAccepted,
  };
}

interface AdditionsWarningProps {
  /** When an email with a new link follows, for whom. */
  newLinkFor?: string;
  busy: boolean;
  /** Whether the page doesn't know yet what would be deleted. */
  isLooking: boolean;
  onWait: () => void;
  onGoOn: () => void;
}

/**
 * In the place of the button that would delete what is being checked. To wait is first and has the
 * focus, unless somebody is writing when this comes.
 */
export function AdditionsWarning(props: AdditionsWarningProps) {
  const { newLinkFor, busy, isLooking, onWait, onGoOn } = props;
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
        {t('adding.warning')}{' '}
        {newLinkFor !== undefined && t('adding.newLink', { practice: isolated(newLinkFor) })}
      </p>
      <MainButton label={t('adding.wait')} busy={busy} onClick={onWait} />
      <TextButton label={t('adding.goOn')} busy={busy || isLooking} onClick={onGoOn} />
    </div>
  );
}
