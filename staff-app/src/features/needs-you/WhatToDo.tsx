import { useId, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { callAgain, tellDone, type CallResult, type WrongCallDay } from '../../api/needsYou';
import type { OpenedRequest } from '../../api/requests';
import { longDate, longDateWithWeekday, writtenDate } from '../../shared/dates';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { WHAT_TO_DO, WHOM_TO_PHONE } from './places';
import { useReasonText } from './useReasonText';
import { useExpectedText, useNumberText, useWhom } from './useWhom';

type Waiting = OpenedRequest['waiting'];
type Call = Waiting['calls'][number];

interface WhatToDoProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** How it stands, in words. */
  status: string;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  /** What became of asking again. */
  reload: 'loading' | 'failed' | undefined;
  /**
   * While names are hidden: it shows them after all, and goes to this place. Until then, neither a name
   * nor a number of a Patient or Signer is here.
   */
  showFirst: ((place: string) => void) | undefined;
  /** Whether the button that asks for more files is there, and nothing is in its way. */
  canAskForMore: boolean;
  onSessionChanged: () => void;
}

type Refusal =
  Exclude<CallResult, { result: 'done' | 'session-changed' | 'day-wrong' }> | { result: 'failed' };

/** Whatever the page showed is still so after these. */
const NOTHING_NEW: readonly Refusal['result'][] = ['failed', 'temporarily-unavailable', 'limit'];

/** Why this Request waits for somebody, what helps, and whom to phone with which words. */
export function WhatToDo(props: WhatToDoProps) {
  // The release before says nothing of it, and it can still answer while this one is installed.
  const waiting = props.request.waiting as Waiting | undefined;
  return waiting ? <WhatWaits {...props} waiting={waiting} /> : null;
}

function WhatWaits(props: WhatToDoProps & { waiting: Waiting }) {
  const { practice, email, request, status, waiting, onChanged, reload, showFirst } = props;
  const { canAskForMore, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const limitText = useLimitText('needsYou.limit');
  const { why, help } = useReasonText();
  /** The day that is typed, while a form is open, and for whom. */
  const [typed, setTyped] = useState<{ about: Call['about']; day: string }>();
  const [wrong, setWrong] = useState<WrongCallDay>();
  const [refusal, setRefusal] = useState<Refusal>();
  const [busy, setBusy] = useState<'day' | 'told'>();
  const [done, setDone] = useState<'putOff' | 'told'>();
  /** A form was closed without saving, so its button gets the focus back. */
  const [kept, setKept] = useState<Call['about']>();
  /** Whether they really told them is asked once, because nothing brings such a call back. */
  const [asks, setAsks] = useState<'asks' | 'kept'>();
  const { reasons, calls, firstDay, lastDay, practiceName } = waiting;
  const open = calls.find(({ about }) => about === typed?.about);
  const others = reasons.filter(({ about }) => !about);

  function begin(what: 'day' | 'told') {
    setBusy(what);
    setWrong(undefined);
    setRefusal(undefined);
    setDone(undefined);
  }

  function refuse(answer: Refusal | { result: 'session-changed' }) {
    if (answer.result === 'session-changed') {
      setRefusal({ result: 'failed' });
      onSessionChanged();
      return;
    }
    setRefusal(answer);
    if (!NOTHING_NEW.includes(answer.result)) {
      onChanged();
    }
  }

  async function save(call: Call, day: string) {
    begin('day');
    const answer = await callAgain(practice, request.id, email, call, day).catch(
      () => ({ result: 'failed' }) as const,
    );
    setBusy(undefined);
    if (answer.result === 'done') {
      setTyped(undefined);
      setDone('putOff');
      onChanged();
    } else if (answer.result === 'day-wrong') {
      setWrong(answer.wrong);
    } else {
      refuse(answer);
    }
  }

  async function told({ ids }: Call) {
    setAsks(undefined);
    begin('told');
    const answer = await tellDone(practice, request.id, email, ids).catch(
      () => ({ result: 'failed' }) as const,
    );
    setBusy(undefined);
    if (answer.result === 'done') {
      setTyped(undefined);
      setDone('told');
      onChanged();
    } else if (answer.result === 'day-wrong') {
      // Nobody typed one.
      setRefusal({ result: 'failed' });
    } else {
      refuse(answer);
    }
  }

  if (reasons.length === 0 && !done && !refusal) {
    return null;
  }
  const problem =
    refusal &&
    (refusal.result === 'limit' ? limitText(refusal) : t(`needsYou.refused.${refusal.result}`));
  return (
    <section
      aria-labelledby={WHAT_TO_DO}
      className="grid justify-items-start gap-3 rounded-xl border-2 border-act px-4 py-4"
    >
      <h2 id={WHAT_TO_DO} tabIndex={-1} className="text-lg font-bold">
        {t('needsYou.todoTitle')}
      </h2>
      <News takesFocus text={done && t(`needsYou.done.${done}`)} />
      <Problem takesFocus text={problem} />
      {(done ?? refusal) && reload === 'failed' && (
        <>
          <Problem text={t('needsYou.notLoaded')} />
          <TextButton label={t('needsYou.again')} onClick={onChanged} />
        </>
      )}
      {reasons.length === 0 && <p>{t('needsYou.nothingHere')}</p>}
      {calls.map((call) => {
        const { about, putOffUntil } = call;
        const ofCall = reasons.filter((need) => need.about === about);
        // Of several news, the last one says how it stands.
        const own = about === 'PATIENT' ? ofCall.toReversed() : ofCall;
        return (
          <div key={about} className="grid w-full justify-items-start gap-3">
            {own.map((need, index) => (
              <div key={`${need.reason} ${String(index)}`}>
                <p className="font-semibold">{why(need)}</p>
                <p>{help(need, canAskForMore)}</p>
              </div>
            ))}
            {about === 'PATIENT' ? (
              <PatientToPhone {...{ call, practiceName, showFirst, request, status }} news={own} />
            ) : (
              <OldPracticeToPhone {...{ practiceName, request }} first={own[0]} />
            )}
            {about === 'PATIENT' &&
              (asks === 'asks' ? (
                <ToldQuestion
                  messages={own.map(why)}
                  onYes={() => void told(call)}
                  onNo={() => {
                    setAsks('kept');
                  }}
                />
              ) : (
                <MainButton
                  label={t(busy === 'told' ? 'needsYou.busy' : 'needsYou.told')}
                  startsWithFocus={asks === 'kept'}
                  busy={busy !== undefined}
                  onClick={() => {
                    setAsks('asks');
                    setRefusal(undefined);
                    setDone(undefined);
                  }}
                />
              ))}
            {putOffUntil && (
              <p>
                {t('needsYou.putOff', { day: longDateWithWeekday(putOffUntil, i18n.language) })}
              </p>
            )}
            {typed && open === call ? (
              <DayForm
                {...{ firstDay, lastDay, wrong }}
                day={typed.day}
                busy={busy !== undefined}
                onTyped={(day) => {
                  setTyped({ about, day });
                  setWrong(undefined);
                }}
                onSave={() => void save(call, typed.day)}
                onKeep={() => {
                  setTyped(undefined);
                  setWrong(undefined);
                  setRefusal(undefined);
                  setKept(about);
                }}
              />
            ) : (
              <TextButton
                label={t(putOffUntil ? 'needsYou.changeDay' : 'needsYou.callAgain')}
                startsWithFocus={kept === about}
                busy={busy !== undefined}
                onClick={() => {
                  setTyped({ about, day: writtenDate(putOffUntil ?? '') });
                  setWrong(undefined);
                  setRefusal(undefined);
                  setDone(undefined);
                  setKept(undefined);
                }}
              />
            )}
          </div>
        );
      })}
      {others.map((need, index) => (
        <div key={`${need.reason} ${String(index)}`}>
          <p className="font-semibold">{why(need)}</p>
          <p>{help(need, canAskForMore)}</p>
        </div>
      ))}
    </section>
  );
}

const SAY = 'w-full rounded-xl bg-sea px-4 py-3 wrap-anywhere';

/** The number is of the Directory, and never one that somebody gave in an answer. */
function OldPracticeToPhone(props: {
  request: OpenedRequest;
  practiceName: string;
  /** The reason to begin with. */
  first: Waiting['reasons'][number] | undefined;
}) {
  const { request, practiceName, first } = props;
  const { t } = useTranslation();
  const { script } = useReasonText();
  const { oldPractice, reference } = request;
  const words = first && script(first, practiceName, reference);
  return (
    <>
      <p className="font-semibold wrap-anywhere">
        {t('needsYou.phoneAt', { name: oldPractice.name, phone: groupPhone(oldPractice.phone) })}
      </p>
      {words && <p className={SAY}>{words}</p>}
    </>
  );
}

function PatientToPhone(props: {
  call: Call;
  request: OpenedRequest;
  status: string;
  /** Each of them is said, the newest first. */
  news: Waiting['reasons'];
  practiceName: string;
  showFirst: WhatToDoProps['showFirst'];
}) {
  const { call, request, status, news, practiceName, showFirst } = props;
  const { t } = useTranslation();
  const whom = useWhom();
  const expectedText = useExpectedText();
  const { tell } = useReasonText();
  const { patient } = request;
  const { name, phone, signer, stillToSign } = call;
  const reader = stillToSign ? 'EXPECTED_SIGNER' : signer ? 'SIGNER' : 'PATIENT';
  const said = news.flatMap((need, index) => tell(need, practiceName, reader, index === 0) ?? []);
  const number = useNumberText()(call);
  return (
    <>
      {showFirst ? (
        <>
          <p className="font-semibold">{whom(call)}</p>
          {stillToSign && <p>{expectedText(phone, undefined)}</p>}
          <TextButton
            label={t('map.panel.details')}
            onClick={() => {
              showFirst(WHOM_TO_PHONE);
            }}
          />
        </>
      ) : (
        <p id={WHOM_TO_PHONE} tabIndex={-1} className="font-semibold wrap-anywhere">
          {name && !stillToSign
            ? t('needsYou.phoneAt', { name, phone: number })
            : `${whom(call)}. ${number}`}
          {signer && name && (
            <span className="block font-normal">{t('needsYou.signedFor', { name, patient })}</span>
          )}
          {stillToSign && <span className="block font-normal">{expectedText(phone, patient)}</span>}
        </p>
      )}
      <p>{t('needsYou.beforeTelling')}</p>
      {news.some(({ message }) => message === 'PROBLEM') && (
        <p>{t('needsYou.statusForYou', { status })}</p>
      )}
      {said.length === news.length ? (
        said.map((words) => (
          <p key={words} className={SAY}>
            {words}
          </p>
        ))
      ) : (
        <p className={SAY}>{t('needsYou.sayPatient', { practice: practiceName })}</p>
      )}
    </>
  );
}

/** What counts as told, before it does. */
function ToldQuestion(props: { messages: string[]; onYes: () => void; onNo: () => void }) {
  const { messages, onYes, onNo } = props;
  const { t } = useTranslation();
  const question = useRef<HTMLParagraphElement>(null);
  const id = useId();
  useLayoutEffect(() => {
    question.current?.focus();
  }, []);
  return (
    <div role="group" aria-labelledby={id} className="grid w-full justify-items-start gap-3">
      <p id={id} ref={question} tabIndex={-1} className="font-semibold">
        {t('needsYou.toldQuestion')}
      </p>
      <ul className="list-disc pl-6">
        {messages.map((message) => (
          <li key={message}>{message}</li>
        ))}
      </ul>
      <p>{t('needsYou.toldEffect')}</p>
      <MainButton label={t('needsYou.toldYes')} onClick={onYes} />
      <TextButton label={t('needsYou.toldNo')} onClick={onNo} />
    </div>
  );
}

interface DayFormProps {
  day: string;
  firstDay: string;
  lastDay: string;
  wrong: WrongCallDay | undefined;
  busy: boolean;
  onTyped: (day: string) => void;
  onSave: () => void;
  onKeep: () => void;
}

function DayForm(props: DayFormProps) {
  const { day, firstDay, lastDay, wrong, busy, onTyped, onSave, onKeep } = props;
  const { t, i18n } = useTranslation();
  const days = (first: string, last: string) => ({
    first: longDate(first, i18n.language),
    last: longDate(last, i18n.language),
  });
  return (
    <form
      noValidate
      className="grid w-full gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          onSave();
        }
      }}
    >
      <Field
        kind="text"
        label={t('needsYou.day')}
        help={t('needsYou.dayHelp', days(firstDay, lastDay))}
        autoComplete="off"
        startsWithFocus
        value={day}
        readOnly={busy}
        problem={wrong && t(`needsYou.wrong.${wrong.why}`, days(wrong.first, wrong.last))}
        onChange={onTyped}
      />
      <div className="justify-self-start">
        <MainButton label={t(busy ? 'needsYou.busy' : 'needsYou.save')} busy={busy} />
      </div>
      <TextButton label={t('needsYou.keep')} busy={busy} onClick={onKeep} />
    </form>
  );
}
