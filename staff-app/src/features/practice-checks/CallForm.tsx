import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { CallCheck } from '../../api/practiceChecks';
import { Choice } from '../../shared/Choice';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Tick } from '../../shared/Tick';
import { personLabel, useTicks, type CheckFormProps } from './form';
import { useProblems } from './useProblems';

/** A call to the listed number, never to one that somebody gave in an email. */
export function CallForm({ now, check, wrong, busy, onSend }: CheckFormProps<CallCheck>) {
  const { t } = useTranslation();
  const [numberCalled, setNumberCalled] = useState('');
  const [person, setPerson] = useState(
    // Not somebody who can't be chosen any more.
    now.practiceAdmins.find(({ id }) => id === check?.practiceAdmin?.id)?.id ?? '',
  );
  const { isTicked, tick } = useTicks<'person' | 'inbox'>(now, check);
  const problemOf = useProblems(wrong);
  const { phone = '', replyInbox } = now.details;
  return (
    <form
      noValidate
      className="grid gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          onSend({
            numberCalled,
            ...(person && { practiceAdmin: person }),
            practiceAdminConfirmed: isTicked('person'),
            replyInboxConfirmed: isTicked('inbox'),
          });
        }
      }}
    >
      <p>{t('checks.callHelp', { phone: groupPhone(phone) })}</p>
      <Field
        kind="phone"
        label={t('checks.numberCalled')}
        help={t('checks.numberCalledHelp')}
        autoComplete="off"
        value={numberCalled}
        onChange={setNumberCalled}
        {...problemOf('NUMBER_WRONG', 'NUMBER_DIFFERENT')}
      />
      <Choice
        label={t('checks.practiceAdmin')}
        none={t('checks.choose')}
        value={person}
        options={now.practiceAdmins.map((one) => ({ value: one.id, label: personLabel(one) }))}
        onChange={(chosen) => {
          setPerson(chosen);
          // Somebody else was confirmed, or nobody yet.
          tick('person', false);
        }}
        {...problemOf('PRACTICE_ADMIN_MISSING')}
      />
      <Tick
        label={t('checks.personConfirmed')}
        checked={isTicked('person')}
        onChange={(checked) => {
          tick('person', checked);
        }}
        {...problemOf('PRACTICE_ADMIN_NOT_CONFIRMED')}
      />
      <Tick
        label={t('checks.inboxConfirmed', { address: replyInbox })}
        checked={isTicked('inbox')}
        onChange={(checked) => {
          tick('inbox', checked);
        }}
        {...problemOf('REPLY_INBOX_NOT_CONFIRMED')}
      />
      <MainButton label={t(busy ? 'checks.recording' : 'checks.record.CALL')} busy={busy} />
    </form>
  );
}
