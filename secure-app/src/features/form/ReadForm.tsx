import { useId, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { SignerForm } from '../../api/forms';
import { Page } from '../../layout/Page';
import { TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { groupPhone, longDate } from '../../shared/texts';

interface ReadFormProps {
  says: SignerForm;
  /** How often Staff changed it while it was open. */
  changes: number;
  status: string | undefined;
  onWrong: () => void;
}

/** All of the form. Its words are under "wording", and each change of them needs a new version. */
export function ReadForm({ says, changes, status, onWrong }: ReadFormProps) {
  const { t, i18n } = useTranslation();
  const { name, practice } = says;
  const born = longDate(says.dateOfBirth, i18n.language);
  const facts: [string, string | undefined][] = [
    [t('wording.name'), name],
    [t('wording.previousName'), says.previousName],
    [t('wording.dateOfBirth'), born],
    [t('wording.phone'), says.phone && groupPhone(says.phone)],
    [t('wording.email'), says.email],
  ];
  return (
    <Page title={t('read.title')} status={status}>
      <Notice text={changes > 0 ? t('read.changed') : undefined} time={changes} takesFocus />
      <p>{t('wording.intro', { name, practice })}</p>
      <Part title={t('wording.detailsHeading')}>
        <dl className="grid gap-3">
          {facts.map(
            ([label, value]) =>
              value && (
                <div key={label} className="grid sm:grid-cols-[12rem_1fr]">
                  <dt className="font-semibold">{label}</dt>
                  <dd className="min-w-0 break-words">{value}</dd>
                </div>
              ),
          )}
        </dl>
        {says.someoneElseSigns && <p>{t('wording.someoneElse', { name })}</p>}
      </Part>
      <Part title={t('wording.agreeHeading')}>
        {says.oldPractices.map((one, place) => (
          <p key={place} className="break-words">
            {t('wording.oldPractice', {
              name,
              born,
              practice,
              oldPractice: one.name,
              suburb: one.suburb,
              state: one.state,
            })}
          </p>
        ))}
      </Part>
      <Part title={t('wording.knowHeading')}>
        <p>{t('wording.filesAcross', { practice })}</p>
        <p>{t('wording.money')}</p>
        <p>{t('wording.child')}</p>
        <p>{t('wording.withdraw', { practice, phone: groupPhone(says.practicePhone) })}</p>
      </Part>
      <TextButton label={t('read.wrong')} onClick={onWrong} />
      <p>{t('read.finished')}</p>
    </Page>
  );
}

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
