import { useTranslation } from 'react-i18next';
import type { SignerForm } from '../../api/forms';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';

interface ConfirmProps {
  says: SignerForm;
  status: string | undefined;
  onYes: () => void;
  onNo: () => void;
  onBack: () => void;
}

/** Whose form it is, in large text. Nobody comes to the signature without a yes. */
export function Confirm({ says, status, onYes, onNo, onBack }: ConfirmProps) {
  const { t } = useTranslation();
  return (
    <Page title={says.question} status={status}>
      <p className="grid gap-2 text-3xl font-bold">
        <span className="min-w-0 break-words">{says.name}</span>
        <span>{says.born}</span>
      </p>
      <MainButton label={says.yes} onClick={onYes} />
      <TextButton label={t('confirm.no')} onClick={onNo} />
      <TextButton label={t('confirm.back')} onClick={onBack} />
    </Page>
  );
}
