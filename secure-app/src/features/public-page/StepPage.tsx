import { useState, type ReactNode, type SyntheticEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { useFirstWrong } from '../../shared/useFirstWrong';
import { ClearButton } from './ClearEverything';
import type { Form } from './useForm';

interface StepPageProps {
  form: Form;
  title: string;
  /** Left out where something else leads on. */
  onNext?: () => void;
  children: ReactNode;
}

/** One group of questions. The title says what it is about, and never whose form it is. */
export function StepPage({ form, title, onNext, children }: StepPageProps) {
  const { t } = useTranslation();
  const { isBusy, isCorrecting, failed, wrong, typed } = form.state;
  const place = useFirstWrong(wrong);
  const send = (event: SyntheticEvent) => {
    event.preventDefault();
    onNext?.();
  };
  // What is said about the list, or about an Old Practice in it, has no field of its own.
  const hasField = wrong.some(
    ({ field }) =>
      field !== 'OLD_PRACTICE' && !(field === 'OLD_PRACTICES' && typed.practices.length > 0),
  );
  // The first field that is wrong takes the focus then, and not the title. Only when the step
  // opens: later, whoever sends it stays where they are.
  const [startsAtField] = useState(hasField);
  return (
    <Page title={title} startsAtNotice={startsAtField}>
      <form ref={place} onSubmit={send} noValidate className="grid gap-5">
        {children}
        <Notice
          text={
            failed &&
            (failed.wait === undefined
              ? t('form.not-sent')
              : t('form.too-busy', { count: failed.wait }))
          }
        />
        {onNext && (
          <MainButton
            label={t(isBusy ? 'form.busy' : isCorrecting ? 'form.save' : 'form.next')}
            busy={isBusy}
          />
        )}
      </form>
      <TextButton label={t('form.back')} onClick={form.back} />
      <ClearButton form={form} />
    </Page>
  );
}
