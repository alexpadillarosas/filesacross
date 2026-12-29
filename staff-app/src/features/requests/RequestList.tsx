import { useCallback, useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import {
  listRequests,
  type EndedMeanwhile,
  type ListedRequest,
  type RequestPlace,
} from '../../api/requests';
import { longDate } from '../../shared/dates';
import { Detail } from '../../shared/Detail';
import { useDateText } from '../../shared/useDateText';
import { PartsEnd } from './PartsEnd';
import { forgetPlace, keepPlace, keptPlace } from './keptPlace';
import { together, useParts } from './useParts';
import { useStatusText } from './useStatusText';

interface RequestListProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  list: 'OPEN' | 'FINISHED';
  onSessionChanged: () => void;
}

/** Each Request in its own row, in the order of the server. */
export function RequestList({ practice, email, list, onSessionChanged }: RequestListProps) {
  const { t } = useTranslation();
  const whose = `${practice} ${email} ${list}`;
  /** Somebody comes back from a Request. Everything is asked for again, so nothing old is shown. */
  const [back] = useState(() => keptPlace(whose));
  useEffect(forgetPlace, []);
  const [meanwhile, setMeanwhile] = useState<EndedMeanwhile[]>([]);
  const load = useCallback(
    async (after: RequestPlace | undefined, signal: AbortSignal) => {
      const answer = await listRequests(practice, email, list, after, signal);
      if (typeof answer === 'string') {
        return answer;
      }
      if (!after) {
        setMeanwhile(answer.endedMeanwhile ?? []);
      }
      let { requests: rows, next } = answer;
      while (!after && back && next && rows.length < back.rows) {
        const more = await listRequests(practice, email, list, next, signal).catch(() => undefined);
        if (more === undefined) {
          // The button for the next part is there.
          break;
        }
        if (typeof more === 'string') {
          return more;
        }
        rows = together(rows, more.requests);
        next = more.next;
      }
      return { rows, next, back: back?.id };
    },
    [practice, email, list, back],
  );
  const parts = useParts(load, onSessionChanged);
  const { rows } = parts;
  return (
    <>
      {meanwhile.map((one) => (
        <AfterSuspension key={one.from} of={one} />
      ))}
      {rows?.length === 0 && <p>{t(`requests.empty.${list}`)}</p>}
      {rows && rows.length > 0 && (
        <ul className="grid gap-3">
          {rows.map((request) => (
            <Row
              key={request.id}
              request={request}
              isOpen={list === 'OPEN'}
              onOpen={() => {
                keepPlace({ whose, rows: rows.length, id: request.id });
              }}
            />
          ))}
        </ul>
      )}
      <PartsEnd of={parts} label={t('requests.more')} />
    </>
  );
}

/** What ended while the practice was suspended that time, because that time runs on. */
function AfterSuspension({ of: { from, to, count, signedUntil } }: { of: EndedMeanwhile }) {
  const { t } = useTranslation();
  const dateText = useDateText();
  return (
    <p className="rounded-xl bg-needbg px-4 py-3 text-need">
      {t('requests.endedMeanwhile', {
        count,
        from: dateText(from),
        to: dateText(to),
        signed: dateText(signedUntil),
      })}
    </p>
  );
}

/** One under the other on a phone, and side by side where there is room. */
function Row(props: { request: ListedRequest; isOpen: boolean; onOpen: () => void }) {
  const { request, isOpen, onOpen } = props;
  const { t, i18n } = useTranslation();
  const dateText = useDateText();
  const statusText = useStatusText();
  const { id, patient, oldPractice, appointment, reference, days, since } = request;
  const { name, suburb, state } = oldPractice;
  const problem = `requests.emailProblem.${request.emailState ?? ''}`;
  return (
    <li className="grid gap-2 rounded-xl border border-line px-4 py-3">
      <Link
        id={id}
        to={`/requests/${id}`}
        onClick={onOpen}
        className="justify-self-start rounded font-semibold wrap-anywhere text-act underline"
      >
        {patient}
      </Link>
      <dl className="grid gap-2 sm:grid-cols-2 lg:grid-cols-5">
        <Detail label={t('directory.entryTitle')}>
          {t('directory.place', { name, suburb, state })}
        </Detail>
        <Detail label={t('requests.status')}>
          {statusText(request)}
          {request.aboutToLeave && <span className="block">{t('requests.aboutToLeave')}</span>}
          {request.locked && <span className="block text-need">{t('requests.linkLocked')}</span>}
          {i18n.exists(problem) && (
            <span className="block text-need">
              {t(problem as 'requests.emailProblem.RETURNED')}
            </span>
          )}
        </Detail>
        {isOpen ? (
          <Detail label={t('requests.waiting')}>{t('requests.days', { count: days })}</Detail>
        ) : (
          <Detail label={t('requests.ended')}>{dateText(since)}</Detail>
        )}
        {appointment && (
          <Detail label={t('requests.appointment')}>{longDate(appointment, i18n.language)}</Detail>
        )}
        <Detail label={t('requests.reference')}>{reference}</Detail>
      </dl>
    </li>
  );
}
