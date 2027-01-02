import { useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import type { BlockedAnswer } from '../../api/wrongPatient';
import { isolated } from '../../shared/isolated';
import { groupPhone } from '../../shared/phone';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { useReasonText } from './Missing';

/** Only in the memory of the page, until somebody closes it or hides the names. */
export interface Blocked {
  answer: BlockedAnswer;
  /** All that were there, as they were called. */
  files: readonly { id: string; name: string; isKept: boolean; hasVirus: boolean }[];
}

interface WrongPatientResultProps {
  blocked: Blocked;
  request: OpenedRequest;
  onClose: () => void;
}

/** What is blocked now, what somebody must still do, and what the Old Practice hears. */
export function WrongPatientResult({ blocked, request, onClose }: WrongPatientResultProps) {
  const { t, i18n } = useTranslation();
  const reasonText = useReasonText(request);
  const limitText = useLimitText('wrong.limit');
  const title = useRef<HTMLHeadingElement>(null);
  useLayoutEffect(() => {
    title.current?.focus();
  }, []);
  const { files, answer } = blocked;
  const { asked, missing, nextAt, oldPracticeTold, downloadedBy } = answer;
  const practice = isolated(request.oldPractice.name);
  const count = files.filter(({ isKept }) => !isKept).length;
  const phone = groupPhone(request.oldPractice.phone);
  const known = missing.filter((one) => i18n.exists(`missing.why.${one}`));
  const people = new Intl.ListFormat(i18n.language).format(downloadedBy.map(isolated));
  const isClosed = request.status === 'CLOSED' || request.status === 'COMPLETE';
  return (
    <section className="grid w-full grid-cols-1 gap-3 rounded-xl border-2 border-act px-4 py-4 wrap-anywhere">
      <h2 ref={title} tabIndex={-1} className="text-lg font-bold">
        {t('wrong.doneTitle', { count })}
      </h2>
      <ul className="grid gap-2">
        {files.map(({ id, name, isKept, hasVirus }) => (
          <li key={id}>
            <bdi className="font-semibold">{name}</bdi>
            <br />
            {t(!isKept ? 'wrong.isBlocked' : hasVirus ? 'record.blocked' : 'wrong.isKept')}
          </li>
        ))}
      </ul>
      <div className="grid gap-1 rounded-xl bg-needbg px-4 py-3 text-need">
        <p className="font-semibold">{t('wrong.deleteCopies')}</p>
        {downloadedBy.length > 0 && <p>{t('wrong.downloadedBy', { count, people })}</p>}
      </div>
      {asked === 'WAITS' ? (
        <>
          <p>{t('wrong.asked.WAITS', { practice })}</p>
          {known.length > 0 && (
            <ul className="list-disc pl-5">
              {known.map((one) => (
                <li key={one}>{reasonText(one)}</li>
              ))}
            </ul>
          )}
          {nextAt && <p>{limitText({ nextAt })}</p>}
          <p>{t('wrong.askLater')}</p>
        </>
      ) : (
        <p>
          {asked === 'NOT_ASKED'
            ? t(isClosed ? 'wrong.asked.CLOSED' : 'wrong.asked.NOT_ASKED', { practice, phone })
            : t(`wrong.asked.${asked}`, { practice })}
        </p>
      )}
      {/* When a link asks for them, now or later, that is the only email. */}
      {(asked === 'OPEN_LINK' || (asked === 'NOT_ASKED' && (oldPracticeTold || isClosed))) && (
        <p>{t(oldPracticeTold ? 'wrong.told' : 'wrong.notTold', { practice, phone })}</p>
      )}
      <TextButton label={t('wrong.close')} onClick={onClose} />
    </section>
  );
}
