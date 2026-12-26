import { useId, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { SignerForm } from '../../api/forms';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';

interface ReadFormProps {
  says: SignerForm;
  /** How often Staff changed it while it was open. */
  changes: number;
  /** Whether that is why the form is shown again. */
  isNews: boolean;
  status: string | undefined;
  onNext: () => void;
  onWrong: () => void;
}

/** All of the form, in the words that the server signs. Nothing here may add to them. */
export function ReadForm({ says, changes, isNews, status, onNext, onWrong }: ReadFormProps) {
  const { t } = useTranslation();
  return (
    <Page title={t('read.title')} status={status} startsAtNotice={isNews}>
      <Notice text={changes > 0 ? t('read.changed') : undefined} time={changes} takesFocus />
      <p className="break-words">{says.intro}</p>
      <Part title={says.detailsHeading}>
        <dl className="grid gap-3">
          {says.details.map(({ label, value }) => (
            <div key={label} className="grid sm:grid-cols-[12rem_1fr]">
              <dt className="font-semibold">{label}</dt>
              <dd className="min-w-0 break-words">{value}</dd>
            </div>
          ))}
        </dl>
        {says.someoneElse && <p className="break-words">{says.someoneElse}</p>}
      </Part>
      <Part title={says.agreeHeading}>
        <Paragraphs texts={says.oldPractices} />
      </Part>
      <Part title={says.knowHeading}>
        <Paragraphs texts={says.know} />
      </Part>
      {says.canSign ? (
        <>
          <p>{t('read.unwilling')}</p>
          <MainButton label={t('read.next')} onClick={onNext} />
        </>
      ) : (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('read.someoneElse')}</p>
      )}
      <TextButton label={t('read.wrong')} onClick={onWrong} />
    </Page>
  );
}

const Paragraphs = ({ texts }: { texts: readonly string[] }) =>
  texts.map((text, place) => (
    <p key={place} className="break-words">
      {text}
    </p>
  ));

function Part({ title, children }: { title: string; children: ReactNode }) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="grid gap-3">
      <h2 id={id} className="text-xl font-bold">
        {title}
      </h2>
      {children}
    </section>
  );
}
