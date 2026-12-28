import { useId, useLayoutEffect, useRef, useState, type SyntheticEvent } from 'react';
import { useTranslation } from 'react-i18next';
import type { ShownLink } from '../../api/links';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { SendingProblem } from './SendingProblem';
import type { LinkStore, LinkView } from './store';
import { timeOf } from './time';

interface EnterCodeProps {
  practice: NonNullable<ShownLink['practice']>;
  /** 0 when no browser is remembered. */
  rememberDays: number;
  view: LinkView;
  store: LinkStore;
}

export function EnterCode({ practice, rememberDays, view, store }: EnterCodeProps) {
  const { t } = useTranslation();
  const id = useId();
  const field = useRef<HTMLInputElement>(null);
  const [typed, setTyped] = useState('');
  const [remember, setRemember] = useState(false);
  const { busy, problem } = view;
  useLayoutEffect(() => {
    // When another code couldn't be sent, the keyboard stays on that button.
    if (problem?.about === 'code') {
      field.current?.focus();
    }
  }, [problem]);
  const send = (event: SyntheticEvent) => {
    event.preventDefault();
    store.enter(typed, remember);
  };
  const words = () => {
    if (problem?.about !== 'code') {
      return undefined;
    }
    const { why } = problem;
    switch (why.result) {
      case 'wrong':
        return t('link.code.wrong', { count: why.triesLeft });
      case 'blocked':
        return t('link.code.blocked', { time: timeOf(why.nextAt) });
      case 'not-a-code':
      case 'too-old':
        return t(`link.code.${why.result}`);
      default:
        return t('link.code.not-sent');
    }
  };
  const isRefused =
    problem?.about === 'code' && !['not-sent', 'too-busy'].includes(problem.why.result);
  return (
    <Page title={t('link.code.title')} status={view.sent && t(`link.code.${view.sent}`)}>
      <p id={`${id}-help`}>{t('link.code.text')}</p>
      <form onSubmit={send} noValidate className="grid gap-5">
        <div className="grid gap-2">
          <label htmlFor={id} className="font-semibold">
            {t('link.code.label')}
          </label>
          {/* As long as it likes to be: a pasted code can bring spaces with it, and the server judges. */}
          <input
            ref={field}
            id={id}
            type="text"
            inputMode="numeric"
            autoComplete="one-time-code"
            spellCheck={false}
            readOnly={busy}
            value={typed}
            onChange={(event) => {
              setTyped(event.target.value);
            }}
            aria-describedby={`${id}-help ${id}-problem`}
            aria-invalid={isRefused}
            className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-xl text-ink"
          />
          <Notice id={`${id}-problem`} text={words()} />
        </div>
        {rememberDays > 0 && (
          <div className="grid gap-1">
            <label className="flex cursor-pointer items-center gap-3">
              <input
                type="checkbox"
                checked={remember}
                disabled={busy}
                onChange={(event) => {
                  setRemember(event.target.checked);
                }}
                aria-describedby={`${id}-remember`}
                className="size-5 shrink-0 accent-act"
              />
              {t('link.code.remember')}
            </label>
            <p id={`${id}-remember`} className="text-soft">
              {t('link.code.rememberHelp', { count: rememberDays })}
            </p>
          </div>
        )}
        <MainButton label={t(busy ? 'link.code.busy' : 'link.code.open')} busy={busy} />
      </form>
      <SendingProblem problem={problem} />
      <TextButton label={t('link.code.another')} busy={busy} onClick={store.askForCode} />
      <p>{t('link.code.nothing', practice)}</p>
    </Page>
  );
}
