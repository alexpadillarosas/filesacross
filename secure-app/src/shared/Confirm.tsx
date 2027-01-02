import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { SignerForm } from '../api/forms';
import { Page } from '../layout/Page';
import { MainButton, TextButton } from './Buttons';
import { Lines } from './Lines';

interface ConfirmProps {
  says: Pick<SignerForm, 'question' | 'yes' | 'name' | 'born' | 'who'>;
  /** Whether it isn't the Patient who signs. */
  isForSomeoneElse: boolean;
  status: string | undefined;
  onYes: () => void;
  onNo: () => void;
  /** Left out where "no" leads to the same place. */
  onBack?: () => void;
  /** What stands below. */
  children?: ReactNode;
}

/** Whose form it is, in large text. Nobody comes to the signature without a yes. */
export function Confirm(props: ConfirmProps) {
  const { says, isForSomeoneElse, status, onYes, onNo, onBack, children } = props;
  const { t } = useTranslation();
  return (
    <Page title={says.question} status={status}>
      {/* Messages will go there, and after the signature nobody can correct it. */}
      {says.who && isForSomeoneElse && <Lines lines={says.who.details} />}
      {says.who && <p>{says.who.text}</p>}
      <p className="grid gap-2 text-3xl font-bold">
        <span>{says.name}</span>
        <span>{says.born}</span>
      </p>
      <MainButton label={says.yes} onClick={onYes} />
      <TextButton label={t('confirm.no')} onClick={onNo} />
      {onBack && <TextButton label={t('confirm.back')} onClick={onBack} />}
      {children}
    </Page>
  );
}
