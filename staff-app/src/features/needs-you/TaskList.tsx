import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, type LinkProps } from 'react-router';
import type { Task } from '../../api/needsYou';
import { longDate } from '../../shared/dates';
import { groupPhone } from '../../shared/phone';
import { usePlaceText } from '../../shared/usePlaceText';
import { useReasonText } from './useReasonText';
import { useExpectedText, useNumberText, useWhom } from './useWhom';

interface TaskListProps {
  /** Of the list. */
  id: string;
  tasks: Task[];
  /** At the practice, as the server says it. */
  today: string;
  /** Then neither a name nor a number of a Patient or Signer is here at all. */
  areHidden: boolean;
  linkOf: (task: Task) => Pick<LinkProps, 'to' | 'state'>;
  onOpen: (task: Task) => void;
}

/** Each task with why it waits and its next step, in the order of the server. It has no page around it. */
export function TaskList({ id, tasks, ...rest }: TaskListProps) {
  return (
    <ul id={id} className="@container/tasks grid gap-3">
      {tasks.map((task) => (
        <TaskRow key={task.id} task={task} {...rest} />
      ))}
    </ul>
  );
}

const TAG = 'rounded-lg border-2 px-2 py-0.5';

function TaskRow(props: Omit<TaskListProps, 'id' | 'tasks'> & { task: Task }) {
  const { task, today, areHidden, linkOf, onOpen } = props;
  const { t, i18n } = useTranslation();
  const { why } = useReasonText();
  const placeText = usePlaceText();
  const expectedText = useExpectedText();
  const numberText = useNumberText();
  const about = useId();
  const { step, call, reference, patient, entry, reasons, urgent, appointment } = task;
  const { callName, phone, signer, stillToSign } = task;
  const oldPractice = task.oldPractice ?? entry;
  const isToPatient = step === 'PHONE_PATIENT';
  const whom = useWhom();
  const button = () => {
    if (step === 'PHONE_OLD_PRACTICE') {
      return oldPractice
        ? t('needsYou.phone', { name: oldPractice.name })
        : t('needsYou.step.unknown');
    }
    if (step === 'PHONE_PATIENT') {
      // Of somebody who was going to sign, nobody knows the name.
      return callName && !areHidden && !stillToSign
        ? t('needsYou.phone', { name: callName })
        : whom(task);
    }
    // A later server can know another one.
    return i18n.exists(`needsYou.step.${step}`)
      ? t(`needsYou.step.${step}`)
      : t('needsYou.step.unknown');
  };
  const number = () => {
    if (isToPatient && areHidden) {
      return undefined;
    }
    if (isToPatient) {
      return numberText({ phone, signer, name: callName });
    }
    return phone ? groupPhone(phone) : t('needsYou.noNumber');
  };
  return (
    <li
      data-task={task.id}
      className="grid items-center gap-x-6 gap-y-3 rounded-xl border border-line px-4 py-3 @min-[40rem]/tasks:grid-cols-[minmax(0,1fr)_16rem]"
    >
      <div className="grid gap-1">
        <p id={about} className="font-semibold wrap-anywhere">
          {entry ? entry.name : areHidden ? reference : patient}
        </p>
        {(urgent || appointment) && (
          <p className="flex flex-wrap gap-2 text-sm font-semibold">
            {urgent && (
              <span className={`${TAG} border-need text-need`}>{t('needsYou.urgent')}</span>
            )}
            {appointment && (
              <span className={`${TAG} border-soft`}>
                {t(`needsYou.appointment.${whenIs(appointment, today)}`, {
                  day: longDate(appointment, i18n.language),
                })}
              </span>
            )}
          </p>
        )}
        {(isToPatient ? reasons.toReversed() : reasons).map((need, index) => (
          <p key={`${need.reason} ${String(index)}`}>{why(need)}</p>
        ))}
        {oldPractice && <p className="wrap-anywhere text-soft">{placeText(oldPractice)}</p>}
        {isToPatient && signer && callName && !areHidden && (
          <p className="wrap-anywhere">{t('needsYou.signedFor', { name: callName, patient })}</p>
        )}
        {isToPatient && stillToSign && (
          <p className="wrap-anywhere">{expectedText(phone, areHidden ? undefined : patient)}</p>
        )}
        {call && <p className="font-semibold">{number()}</p>}
      </div>
      <Link
        {...linkOf(task)}
        aria-describedby={about}
        className="w-full rounded-xl bg-act px-4 py-3 text-center font-bold wrap-anywhere text-on hover:bg-act2"
        onClick={() => {
          onOpen(task);
        }}
      >
        {button()}
      </Link>
    </li>
  );
}

/** Days are the same in every time zone, so this needs no clock. */
function whenIs(day: string, today: string): 'today' | 'tomorrow' | 'past' | 'other' {
  const days = (Date.parse(day) - Date.parse(today)) / 86_400_000;
  return days === 0 ? 'today' : days === 1 ? 'tomorrow' : days < 0 ? 'past' : 'other';
}
