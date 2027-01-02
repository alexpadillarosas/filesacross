import { useTranslation } from 'react-i18next';
import type { WrongAddress } from '../../api/publicPage';
import { Field } from '../../shared/Field';
import { TextButton } from '../../shared/TextButton';

interface AddressFieldProps {
  /** What stands before every address. */
  start: string;
  value: string;
  onChange: (address: string) => void;
  wrong: WrongAddress | undefined;
  busy: boolean;
  /** When it takes the place of the question that had the focus. */
  startsWithFocus: boolean;
}

/** The last part of the address of a public page, with another one when it can't be used. */
export function AddressField(props: AddressFieldProps) {
  const { start, value, onChange, wrong, busy, startsWithFocus } = props;
  const { t } = useTranslation();
  const proposal = wrong?.proposal;
  return (
    <div className="grid gap-2">
      <Field
        kind="web"
        label={t('publicPage.address')}
        help={t('publicPage.addressHelp', { start })}
        autoComplete="off"
        value={value}
        readOnly={busy}
        onChange={onChange}
        startsWithFocus={startsWithFocus}
        problem={
          wrong &&
          [
            t(`publicPage.wrong.${wrong.why}`),
            ...(proposal ? [t('publicPage.couldTake', { proposal })] : []),
          ].join(' ')
        }
      />
      {proposal && (
        <TextButton
          label={t('publicPage.take', { proposal })}
          busy={busy}
          onClick={() => {
            onChange(proposal);
          }}
        />
      )}
    </div>
  );
}
