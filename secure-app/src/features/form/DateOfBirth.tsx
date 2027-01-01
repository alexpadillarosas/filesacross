import { useId, useLayoutEffect, useRef, useState, type SyntheticEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { Page } from '../../layout/Page';
import { MainButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import type { Visit } from './visit';

interface DateOfBirthProps {
  visit: Visit;
  status: string | undefined;
  onGive: (typed: string) => void;
}

/** What comes before the form. It says nothing about whose form it is. */
export function DateOfBirth({ visit, status, onGive }: DateOfBirthProps) {
  const { t } = useTranslation();
  const id = useId();
  const field = useRef<HTMLInputElement>(null);
  const [typed, setTyped] = useState('');
  const { busy, problem, changes } = visit;
  // The email doesn't say what the form is about, so neither does this.
  const isAtHome = visit.device === 'EMAIL';
  useLayoutEffect(() => {
    if (problem) {
      field.current?.focus();
    }
  }, [problem]);
  const send = (event: SyntheticEvent) => {
    event.preventDefault();
    onGive(typed);
  };
  return (
    <Page title={t('birth.title')} status={status}>
      {changes > 0 && <Notice text={t('birth.changed')} />}
      <p id={`${id}-help`}>{t(isAtHome ? 'atHome.birth.help' : 'birth.help')}</p>
      <form onSubmit={send} noValidate className="grid gap-5">
        <div className="grid gap-2">
          <label htmlFor={id} className="font-semibold">
            {t('birth.label')}
          </label>
          <input
            ref={field}
            id={id}
            type="text"
            // Never what the last person typed.
            autoComplete="off"
            spellCheck={false}
            readOnly={busy}
            value={typed}
            onChange={(event) => {
              setTyped(event.target.value);
            }}
            aria-describedby={`${id}-help ${id}-problem`}
            aria-invalid={problem === 'wrong' || problem === 'not-a-date'}
            className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-xl text-ink"
          />
          <Notice
            id={`${id}-problem`}
            text={
              problem &&
              t(isAtHome && problem === 'wrong' ? 'atHome.birth.wrong' : `birth.${problem}`)
            }
          />
        </div>
        <MainButton label={t(busy ? 'birth.busy' : 'birth.next')} busy={busy} />
      </form>
    </Page>
  );
}
