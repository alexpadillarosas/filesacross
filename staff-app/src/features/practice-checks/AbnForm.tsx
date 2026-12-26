import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { AbnCheck } from '../../api/practiceChecks';
import { groupAbn } from '../../shared/abn';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { Tick } from '../../shared/Tick';
import { useTicks, type CheckFormProps } from './form';
import { useProblems } from './useProblems';

/** What the public register says. A person looks it up. */
export function AbnForm({ now, check, wrong, busy, onSend }: CheckFormProps<AbnCheck>) {
  const { t } = useTranslation();
  const [registerName, setRegisterName] = useState(check?.registerName ?? '');
  const { isTicked, tick } = useTicks<'confirmed'>(now, check);
  const problemOf = useProblems(wrong);
  return (
    <form
      noValidate
      className="grid gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          onSend({ registerName, confirmed: isTicked('confirmed') });
        }
      }}
    >
      <p>{t('checks.abnHelp', { abn: groupAbn(now.details.abn) })}</p>
      <Field
        kind="text"
        label={t('checks.registerName')}
        help={t('checks.registerNameHelp')}
        autoComplete="off"
        value={registerName}
        onChange={setRegisterName}
        {...problemOf('REGISTER_NAME_MISSING', 'REGISTER_NAME_TOO_LONG')}
      />
      <Tick
        label={t('checks.abnConfirmed', { name: now.details.name })}
        checked={isTicked('confirmed')}
        onChange={(checked) => {
          tick('confirmed', checked);
        }}
        {...problemOf('ABN_NOT_CONFIRMED')}
      />
      <MainButton label={t(busy ? 'checks.recording' : 'checks.record.ABN')} busy={busy} />
    </form>
  );
}
