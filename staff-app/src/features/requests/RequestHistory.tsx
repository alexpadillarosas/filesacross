import { useCallback, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { askedFilesOf } from '../../api/moreFiles';
import {
  earlierHistory,
  type HistoryEntry,
  type OpenedBy,
  type OpenedRequest,
} from '../../api/requests';
import { longDate } from '../../shared/dates';
import { useMomentText } from '../../shared/useMomentText';
import { PartsEnd } from './PartsEnd';
import { useDeviceText } from './useDeviceText';
import { partOf, useParts } from './useParts';
import { useRefusedText } from './useRefusedText';

interface RequestHistoryProps {
  practice: string;
  page: OpenedBy;
  /** As it was opened, with the newest entries. */
  opened: OpenedRequest;
  onSessionChanged: () => void;
}

const part = ({ history, moreHistory }: Pick<OpenedRequest, 'history' | 'moreHistory'>) => ({
  rows: history,
  next: moreHistory ? history.at(-1)?.id : undefined,
});

/** What happened to a Request, the newest first. Nobody can change it. */
export function RequestHistory({ practice, page, opened, onSessionChanged }: RequestHistoryProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const sentence = useSentence(opened);
  const who = useWho();
  const { id } = opened;
  const load = useCallback(
    async (before: string | undefined, signal: AbortSignal) =>
      // The newest ones came with the Request.
      before === undefined
        ? { rows: [] }
        : partOf(await earlierHistory(practice, id, page, before, signal), part),
    [practice, id, page],
  );
  const parts = useParts(load, onSessionChanged, part(opened));
  const [seen, setSeen] = useState(opened.history);
  if (seen !== opened.history) {
    // It was loaded again. Earlier entries that are there stay, and so does the keyboard.
    setSeen(opened.history);
    parts.renew(part(opened));
  }
  return (
    <section className="grid gap-3">
      <h2 className="text-lg font-bold">{t('history.title')}</h2>
      <ol className="grid gap-3">
        {parts.rows?.map((entry) => (
          <li
            key={entry.id}
            id={entry.id}
            tabIndex={-1}
            className="rounded-xl border border-line px-4 py-3 wrap-anywhere"
          >
            <p>{sentence(entry)}</p>
            <p className="text-sm text-soft">
              {t('history.when', {
                moment: momentText(entry.at),
                who: who(entry),
              })}
            </p>
          </li>
        ))}
      </ol>
      <PartsEnd of={parts} label={t('history.more')} />
    </section>
  );
}

/** Never a code, as below. */
function useWho() {
  const { t, i18n } = useTranslation();
  return ({ name, actor }: HistoryEntry): string =>
    name ??
    (actor && i18n.exists(`history.actor.${actor}`)
      ? t(`history.actor.${actor}`)
      : t('history.somebody'));
}

/** Which of its two days an entry has, or that they are the same. */
const daysOf = ({ dayBefore, dayAfter }: HistoryEntry) =>
  !dayAfter ? 'ended' : !dayBefore ? 'first' : dayBefore === dayAfter ? 'same' : 'changed';

/** Never a code, also when the server knows something that this page doesn't know yet. */
function useSentence(opened: OpenedRequest) {
  const { patient, oldPractice } = opened;
  const { t, i18n } = useTranslation();
  const deviceText = useDeviceText();
  const refusedText = useRefusedText();
  /** When more files were asked for first. What was sent since then is called all or a part of that. */
  const askedAt = askedFilesOf(opened).at(-1)?.at;
  return (entry: HistoryEntry): string => {
    const { event, from, to, closedReason, changed, problem, formEnded, signedBy } = entry;
    const device = deviceText(entry.device);
    const nameOf = (status: typeof from) =>
      status && i18n.exists(`request.status.${status}`) ? t(`request.status.${status}`) : undefined;
    if (event === 'REQUEST_STATUS_CHANGED') {
      if (closedReason && i18n.exists(`request.closed.${closedReason}`)) {
        const reason = t(`request.closed.${closedReason}`);
        const choice = `stop.choice.${entry.choice ?? ''}`;
        return i18n.exists(choice)
          ? t('history.closedFor', { reason, choice: t(choice as 'stop.choice.OTHER') })
          : t('history.closed', { reason });
      }
      const names = { from: nameOf(from), to: nameOf(to) };
      if (from === 'CLOSED' && names.to) {
        return t('history.reopened', { to: names.to });
      }
      const answer = `answer.kind.${entry.answer ?? ''}`;
      if (names.from && names.to && i18n.exists(answer)) {
        return t('history.answered', { ...names, answer: t(answer as 'answer.kind.NEEDS_HELP') });
      }
      return t(
        !names.to
          ? `history.event.${event}`
          : names.from
            ? 'history.statusFromTo'
            : 'history.statusTo',
        names,
      );
    }
    const known = changed.filter((one) => i18n.exists(`history.part.${one}`));
    if (event === 'SIGNING_PACK_CHANGED' && known.length > 0) {
      const list = new Intl.ListFormat(i18n.language).format(
        known.map((one) => t(`history.part.${one}`)),
      );
      return t('history.partsChanged', { list });
    }
    if (event === 'SIGNING_RETURNED' && problem && i18n.exists(`signing.correction.${problem}`)) {
      const returned = entry.device === 'EMAIL' ? 'history.linkReturned' : 'history.returned';
      return t(returned, { device, what: t(`signing.correction.${problem}`) });
    }
    const linkEnded = `history.linkEnded.${formEnded ?? ''}`;
    if (event === 'SIGNING_ENDED' && entry.device === 'EMAIL' && i18n.exists(linkEnded)) {
      const ended = t(linkEnded as 'history.linkEnded.UNUSED');
      return entry.wrongDates
        ? t('history.withWrongDates', { ended, count: entry.wrongDates })
        : ended;
    }
    const linkEmail = `history.${entry.earlierSending ? 'earlierLinkEmail' : 'linkEmail'}.${entry.emailProblem ?? ''}`;
    if (event === 'SIGNING_LINK_RETURNED' && i18n.exists(linkEmail)) {
      return t(linkEmail as 'history.linkEmail.RETURNED');
    }
    if (event === 'SIGNING_ENDED' && formEnded && i18n.exists(`history.formEnded.${formEnded}`)) {
      const ended = t(`history.formEnded.${formEnded as 'LEFT'}`, { device });
      return entry.wrongDates
        ? t('history.withWrongDates', { ended, count: entry.wrongDates })
        : ended;
    }
    const { dayBefore, dayAfter, notSent } = entry;
    if (event === 'REQUEST_DEADLINE_CHANGED' && dayBefore && dayAfter) {
      return t('history.deadline', {
        before: longDate(dayBefore, i18n.language),
        after: longDate(dayAfter, i18n.language),
      });
    }
    const reminder = `history.${entry.earlierSending ? 'earlierReminder' : 'reminder'}.${event ?? ''}`;
    if (entry.reminder && i18n.exists(reminder)) {
      return t(reminder as 'history.reminder.REMINDER_MADE', { number: entry.reminder });
    }
    if (dayAfter && !entry.reminder) {
      const asked = `history.${entry.earlierSending ? 'earlierAskedReminder' : 'askedReminder'}.${event ?? ''}`;
      if (i18n.exists(asked)) {
        return t(asked as 'history.askedReminder.REMINDER_MADE', {
          day: longDate(dayAfter, i18n.language),
        });
      }
    }
    const { callTo, told } = entry;
    if (event === 'CALL_AGAIN_CHOSEN' && callTo && i18n.exists(`history.putOff.${callTo}.first`)) {
      return t(`history.putOff.${callTo}.${dayBefore ? 'changed' : 'first'}`, {
        before: dayBefore && longDate(dayBefore, i18n.language),
        after: dayAfter && longDate(dayAfter, i18n.language),
      });
    }
    if (event === 'PERSON_TOLD' && told && i18n.exists(`history.told.${told}`)) {
      return t(`history.told.${told}`);
    }
    const { notTold } = entry;
    const reader = `history.emailed.reader.${signedBy ?? ''}`;
    if (told && i18n.exists(reader)) {
      const names = { reader: t(reader as 'history.emailed.reader.PATIENT') };
      if (event === 'PERSON_EMAILED' && i18n.exists(`history.emailed.${told}`)) {
        return t(`history.emailed.${told}`, names);
      }
      const failed = `history.notEmailed.${notTold ?? ''}.${told}`;
      if (event === 'PERSON_NOT_EMAILED' && i18n.exists(failed)) {
        return t(failed as 'history.notEmailed.CAME_BACK.SENT', names);
      }
    }
    const days = `history.day.${event ?? ''}.${daysOf(entry)}`;
    if (i18n.exists(days)) {
      return t(days as 'history.day.REMINDERS_PAUSED.changed', {
        before: dayBefore && longDate(dayBefore, i18n.language),
        after: dayAfter && longDate(dayAfter, i18n.language),
      });
    }
    if (event === 'SENDING_STOPPED' && notSent && i18n.exists(`missing.why.${notSent}`)) {
      return t('history.notSent', { why: t(`missing.why.${notSent}`) });
    }
    const { checkBefore, checkAfter } = entry;
    const check = `history.patientCheck.${event ?? ''}`;
    if (event && i18n.exists(check)) {
      const how = (kind: typeof checkBefore) =>
        kind && i18n.exists(`patientCheck.kind.${kind}`)
          ? t(`patientCheck.kind.${kind}`)
          : undefined;
      const [before, after] = [how(checkBefore), how(checkAfter)];
      const isWhole =
        event === 'PRIVATE_PERSON_CHECKED'
          ? after
          : event === 'PRIVATE_PERSON_CHECK_CHANGED'
            ? before && after
            : before;
      if (isWhole) {
        return t(check as 'history.patientCheck.PRIVATE_PERSON_CHECK_CHANGED', {
          event: t(`history.event.${event}`, { device }),
          before,
          after,
        });
      }
    }
    const earlier = `history.earlierSending.${event ?? ''}`;
    if (entry.earlierSending && i18n.exists(earlier)) {
      return t(earlier as 'history.earlierSending.SENT_EMAIL_CAME_BACK');
    }
    const isForMore = askedAt !== undefined && Date.parse(entry.at) >= Date.parse(askedAt);
    const sent = `history.${isForMore ? 'moreSent' : 'recordsSent'}.${entry.sentAs ?? ''}`;
    if (event === 'RECORDS_SENT' && entry.files && i18n.exists(sent, { count: entry.files })) {
      return t(sent as 'history.recordsSent.FULL', { count: entry.files });
    }
    const { files, refused, returned } = entry;
    if (event === 'FILES_REFUSED' && files && refused) {
      return t('history.filesRefused', { reasons: refusedText([{ why: refused, count: files }]) });
    }
    if (event === 'FILES_RECEIVED' && files) {
      const all = t('history.filesReceived', { count: files });
      return entry.leftOut
        ? `${all} ${t('history.receivedWithout', { count: entry.leftOut })}`
        : all;
    }
    if (event === 'FILES_LEFT_OUT' && files) {
      return t('history.filesLeftOut', { count: files });
    }
    if (event === 'FILES_CONFIRMED' && files) {
      const names = { count: files, practice: oldPractice.name, patient };
      return entry.saidBy
        ? t('history.filesConfirmedBy', { ...names, name: entry.saidBy })
        : t('history.filesConfirmed', names);
    }
    const why = `history.filesReturned.${returned ?? ''}`;
    if (event === 'FILES_RETURNED' && returned === 'NO_ANSWER') {
      return t('history.filesReturned.NO_ANSWER');
    }
    if (event === 'FILES_RETURNED' && files && i18n.exists(why, { count: files })) {
      return t(why as 'history.filesReturned.NOT_CHECKED', { count: files });
    }
    const { file, round } = entry;
    if (event === 'FILE_DOWNLOADED' && file) {
      return round && round > 1
        ? t('history.laterFileDownloaded', { number: file, round })
        : t('history.fileDownloaded', { number: file });
    }
    const { whose, notReached } = entry;
    const answered = `history.fileAnswered.${whose ?? ''}`;
    if (event === 'FILE_ANSWERED' && file && round && i18n.exists(answered)) {
      return t(answered as 'history.fileAnswered.THEIRS', { number: file, round, patient });
    }
    if (event === 'BLOCKED_FILES_DELETED' && files) {
      return t('history.blockedFilesDeleted', { count: files });
    }
    const lost = `history.blockedEmail.${notReached ?? ''}`;
    if (event === 'BLOCKED_EMAIL_NOT_DELIVERED' && i18n.exists(lost)) {
      return t(lost as 'history.blockedEmail.OLD_PRACTICE');
    }
    if (event === 'RECEIVED_FILES_CONFIRMED' && files) {
      const all = t('history.rightPatient', { count: files, patient });
      return entry.blocked ? `${all} ${t('history.blockedToo', { count: entry.blocked })}` : all;
    }
    if (event === 'UNCONFIRMED_FILES_DELETED' && files) {
      const isBlocked = entry.blocked === files;
      const all =
        round && round > 1
          ? t(isBlocked ? 'history.laterBlockedDeleted' : 'history.laterUnconfirmedDeleted', {
              count: files,
              round,
            })
          : t(isBlocked ? 'history.blockedDeleted' : 'history.unconfirmedDeleted', {
              count: files,
            });
      return entry.blocked && !isBlocked
        ? `${all} ${t('files.blockedOfThem', { count: entry.blocked })}`
        : all;
    }
    const receipt = `history.receiptNotDelivered.${entry.receipt ?? ''}`;
    if (event === 'RECEIPT_NOT_DELIVERED' && i18n.exists(receipt)) {
      return t(receipt as 'history.receiptNotDelivered.DELIVERY');
    }
    const printed = `history.ofVersion.${event ?? ''}`;
    if (entry.version && i18n.exists(printed)) {
      return t(printed as 'history.ofVersion.FORM_PRINTED', { version: entry.version });
    }
    const signed = `history.signed.${signedBy ?? ''}.${entry.method ?? ''}`;
    if (event === 'SIGNING_FINISHED' && i18n.exists(signed)) {
      return t(signed as 'history.signed.PATIENT.DRAWN', { device });
    }
    return event && i18n.exists(`history.event.${event}`)
      ? t(`history.event.${event}`, { device })
      : t('history.unknown');
  };
}
