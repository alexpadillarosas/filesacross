import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { SupportEmailSent, SupportEntry, SupportFile, SupportOpened } from '../../api/support';
import { longDate } from '../../shared/dates';
import { Detail } from '../../shared/Detail';
import { sizeOf } from '../../shared/size';
import { useMomentText } from '../../shared/useMomentText';
import { TimesNote } from './TimesNote';
import { RequestFacts } from './SupportSearch';
import { useSupportText } from './useSupportText';

/** One Request as the Super Admin sees it. Nothing here can be changed, and nothing leads on. */
export function OpenedForSupport({ opened }: { opened: SupportOpened }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const { request, closedReason, notSent, signBy, sendBy, deleteAt } = opened;
  const { emails, files, history, notShown } = opened;
  return (
    <>
      <p>{t('support.readOnly')}</p>
      <p className="text-sm text-soft">{t('support.notShown')}</p>
      <p className="text-sm text-soft">{t('support.asOf', { moment: momentText(opened.asOf) })}</p>
      <TimesNote />
      {opened.suspended && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('support.suspended')}</p>
      )}
      <dl className="grid gap-2">
        <Detail label={t('support.patient')}>{opened.patientName}</Detail>
        <Detail label={t('support.dateOfBirth')}>
          {longDate(opened.dateOfBirth, i18n.language)}
        </Detail>
      </dl>
      <RequestFacts request={request} />
      {(closedReason ?? notSent ?? signBy ?? sendBy ?? deleteAt) && (
        <dl className="grid gap-2">
          {closedReason && i18n.exists(`support.closed.${closedReason}`) && (
            <Detail label={t('support.closedBecause')}>
              {t(`support.closed.${closedReason}`)}
            </Detail>
          )}
          {notSent && i18n.exists(`support.notSent.${notSent}`) && (
            <Detail label={t('support.notSentBecause')}>{t(`support.notSent.${notSent}`)}</Detail>
          )}
          {signBy && <Detail label={t('support.signBy')}>{momentText(signBy)}</Detail>}
          {sendBy && <Detail label={t('support.sendBy')}>{momentText(sendBy)}</Detail>}
          {deleteAt && <Detail label={t('support.deleteAt')}>{momentText(deleteAt)}</Detail>}
        </dl>
      )}
      <Part heading={t('support.emails')} none={t('support.noEmails')} isEmpty={!emails.length}>
        {emails.map((email, place) => (
          <Email key={place} email={email} />
        ))}
      </Part>
      {opened.moreEmails && <p>{t('support.moreParts', { count: emails.length })}</p>}
      <Part heading={t('support.files')} none={t('support.noFiles')} isEmpty={!files.length}>
        {files.map((file, place) => (
          <File key={place} file={file} />
        ))}
      </Part>
      {opened.moreFiles && <p>{t('support.moreParts', { count: files.length })}</p>}
      <Part heading={t('support.history')} none={t('support.noHistory')} isEmpty={!history.length}>
        {history.map((entry) => (
          <Entry key={entry.id} entry={entry} />
        ))}
      </Part>
      {opened.moreHistory && <p>{t('support.moreHistory', { count: history.length })}</p>}
      {notShown > 0 && <p>{t('support.newerEntries', { count: notShown })}</p>}
    </>
  );
}

interface PartProps {
  heading: string;
  none: string;
  isEmpty: boolean;
  children: ReactNode;
}

function Part({ heading, none, isEmpty, children }: PartProps) {
  return (
    <section className="grid gap-3">
      <h2 className="text-lg font-bold">{heading}</h2>
      {isEmpty ? <p>{none}</p> : <ol className="grid gap-3">{children}</ol>}
    </section>
  );
}

const ROW = 'grid gap-1 rounded-xl border border-line px-4 py-3 wrap-anywhere';

function Email({ email: { email, madeAt, state } }: { email: SupportEmailSent }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  return (
    <li className={ROW}>
      <p>
        {email && i18n.exists(`support.emailName.${email}`)
          ? t(`support.emailName.${email}`)
          : t('support.otherEmail')}
      </p>
      <p className="font-semibold">
        {state && i18n.exists(`support.email.${state}`)
          ? t(`support.email.${state}`)
          : t('support.unknownState')}
      </p>
      <p className="text-sm text-soft">{t('support.writtenAt', { moment: momentText(madeAt) })}</p>
    </li>
  );
}

function File({ file }: { file: SupportFile }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const { round, number, state, since, size, why } = file;
  const name = round
    ? t(number ? 'support.fileOfRound' : 'support.fileWithoutNumber', { number, round })
    : t(number ? 'support.paperScanNumber' : 'support.paperScan', { number });
  const stateText =
    state && i18n.exists(`support.state.${state}`)
      ? t(`support.state.${state}`)
      : t('support.unknownState');
  return (
    <li className={ROW}>
      <p>{name}</p>
      <p className="font-semibold">
        {since
          ? t('support.fileState', { state: stateText, moment: momentText(since) })
          : stateText}
      </p>
      {why && i18n.exists(`support.why.${why}`) && <p>{t(`support.why.${why}`)}</p>}
      {size > 0 && <p className="text-sm text-soft">{sizeOf(size, i18n.language)}</p>}
    </li>
  );
}

function Entry({ entry }: { entry: SupportEntry }) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const details = useDetails(entry);
  const { event, at, by } = entry;
  // The page has no words for one that only a newer server knows, and for one that is hidden.
  const key = `support.event.${event}`;
  return (
    <li className={ROW}>
      <p>{i18n.exists(key) ? t(key as 'support.event.LINK_OPENED') : t('support.unknownEvent')}</p>
      {details.length > 0 && <p className="text-sm">{details.join(' ')}</p>}
      <p className="text-sm text-soft">
        {t('support.who', {
          moment: momentText(at),
          who:
            by && i18n.exists(`support.by.${by}`) ? t(`support.by.${by}`) : t('support.somebody'),
        })}
      </p>
    </li>
  );
}

/** Each is a short sentence. Nothing for what the server doesn't say, or this page doesn't know. */
function useDetails(entry: SupportEntry): string[] {
  const { t, i18n } = useTranslation();
  const text = useSupportText();
  const { from, to, closedReason, ended, notSent, refused, returned, emailProblem } = entry;
  const { dayBefore, dayAfter, files, leftOut, blocked, reminder, file, round } = entry;
  const { days, wrongTries } = entry;
  const known = (key: string) => i18n.exists(key);
  return [
    from && to && t('support.fromTo', { from: text.status(from), to: text.status(to) }),
    !from && to && t('support.to', { to: text.status(to) }),
    closedReason &&
      known(`support.closed.${closedReason}`) &&
      `${t(`support.closed.${closedReason}`)}.`,
    ended && known(`support.ended.${ended}`) && t(`support.ended.${ended}`),
    notSent && known(`support.notSent.${notSent}`) && t(`support.notSent.${notSent}`),
    refused && known(`support.why.${refused}`) && t(`support.why.${refused}`),
    returned && known(`support.returned.${returned}`) && t(`support.returned.${returned}`),
    emailProblem &&
      known(`support.emailProblem.${emailProblem}`) &&
      t(`support.emailProblem.${emailProblem}`),
    dayAfter && t('support.dayAfter', { day: longDate(dayAfter, i18n.language) }),
    dayBefore && t('support.dayBefore', { day: longDate(dayBefore, i18n.language) }),
    file && t('support.fileNumber', { number: file }),
    reminder && t('support.reminder', { number: reminder }),
    files && t('support.filesCount', { count: files }),
    leftOut && t('support.leftOut', { count: leftOut }),
    blocked && t('support.blocked', { count: blocked }),
    round && t('support.round', { number: round }),
    days && t('support.days', { count: days }),
    wrongTries && t('support.wrongTries', { count: wrongTries }),
  ].filter((one) => typeof one === 'string' && one !== '') as string[];
}
