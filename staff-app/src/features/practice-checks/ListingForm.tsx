import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { ListingCheck } from '../../api/practiceChecks';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Tick } from '../../shared/Tick';
import { useTicks, type CheckFormProps } from './form';
import { useProblems } from './useProblems';

/** A public page that shows the practice. We never open it ourselves. */
export function ListingForm({ now, check, wrong, busy, onSend }: CheckFormProps<ListingCheck>) {
  const { t } = useTranslation();
  const [address, setAddress] = useState(check?.listing ?? '');
  const { isTicked, tick } = useTicks<'confirmed'>(now, check);
  const problemOf = useProblems(wrong);
  const { name, phone = '' } = now.details;
  return (
    <form
      noValidate
      className="grid gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          onSend({ address, confirmed: isTicked('confirmed') });
        }
      }}
    >
      <p>{t('checks.listingHelp')}</p>
      <Field
        kind="web"
        label={t('checks.listing')}
        help={t('checks.listingAddressHelp')}
        autoComplete="off"
        value={address}
        onChange={setAddress}
        {...problemOf('LISTING_WRONG')}
      />
      <Tick
        label={t('checks.listingConfirmed', { name, phone: groupPhone(phone) })}
        checked={isTicked('confirmed')}
        onChange={(checked) => {
          tick('confirmed', checked);
        }}
        {...problemOf('LISTING_NOT_CONFIRMED')}
      />
      <MainButton label={t(busy ? 'checks.recording' : 'checks.record.LISTING')} busy={busy} />
    </form>
  );
}
