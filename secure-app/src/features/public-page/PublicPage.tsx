import { practiceColours } from '@filesacross/ui-tokens/practiceColour';
import { useEffect, useState, useSyncExternalStore, type CSSProperties } from 'react';
import { useTranslation } from 'react-i18next';
import type { OpenPage } from '../../api/publicPages';
import '../../i18n/publicForm';
import { Page } from '../../layout/Page';
import { MainButton } from '../../shared/Buttons';
import { Warning } from '../../shared/Warning';
import { ClearButton, ClearQuestion } from './ClearEverything';
import { OldPracticesStep } from './OldPracticesStep';
import { Opening } from './Opening';
import { ContactStep, HelperStep, PersonStep, WhomStep } from './Steps';
import { useForm, type Form } from './useForm';
import { AddressStep, CodeStep, ConfirmStep, Signed, SignStep } from './SigningSteps';
import { createPageVisit } from './visit';
import { WholeForm } from './WholeForm';

const STEPS = ['who', 'sign', 'ask'] as const;

/**
 * Where the patients of a practice start. When it can't be used, it never says why, and neither the
 * name of a practice nor its number.
 *
 * @param address what stands after "/p/"
 */
export default function PublicPage({ address }: { address: string }) {
  const { t } = useTranslation();
  const [visit] = useState(() => createPageVisit(address));
  const view = useSyncExternalStore(visit.subscribe, visit.now);
  useEffect(() => visit.start(), [visit]);
  const { place, warning, unreachable } = view;
  switch (place.at) {
    case 'opening':
      return <Opening />;
    case 'not-opened':
      return <Opening onAgain={visit.openAgain} />;
    case 'not-available':
      return (
        <Page title={t('page.none.title')}>
          <p>{t('page.none.text')}</p>
        </Page>
      );
    case 'shown':
      return (
        <>
          {/* Whoever comes after the end of a visit finds nothing of the one before. */}
          <Shown key={view.round} page={place.page} isStillOpen={visit.isStillOpen} />
          {warning?.isLast && (
            <Warning
              title={t('page.warning.lastTitle')}
              text={t('page.warning.last', { count: warning.minutes })}
              problem={undefined}
              button={t('page.warning.goOn')}
              onPress={visit.seenLast}
            />
          )}
          {warning?.isLast === false && (
            <Warning
              title={t('page.warning.title')}
              text={t('page.warning.text', { count: warning.minutes })}
              problem={unreachable ? t('page.warning.notSent') : undefined}
              button={t('page.warning.stay')}
              onPress={visit.needMoreTime}
            />
          )}
        </>
      );
  }
}

interface ShownProps {
  page: OpenPage;
  isStillOpen: () => Promise<boolean>;
}

function Shown({ page, isStillOpen }: ShownProps) {
  const { colour } = page;
  return (
    // Nobody checked the colour, so only shades of it are used that can be read.
    <div style={colour ? (practiceColours(colour) as CSSProperties) : undefined}>
      <Place page={page} isStillOpen={isStillOpen} />
    </div>
  );
}

function Place({ page, isStillOpen }: ShownProps) {
  const form = useForm(page.page, isStillOpen);
  return (
    <>
      {form.state.signed ? (
        <Signed page={page} as={form.state.signed} />
      ) : (
        <StepOfForm form={form} page={page} isStillOpen={isStillOpen} />
      )}
      <ClearQuestion form={form} />
    </>
  );
}

function StepOfForm({ form, page, isStillOpen }: ShownProps & { form: Form }) {
  const { at, ready } = form.state;
  switch (at) {
    case 'start':
      return <Start form={form} page={page} />;
    case 'whom':
      return <WhomStep form={form} />;
    case 'person':
      return <PersonStep form={form} />;
    case 'contact':
      return <ContactStep form={form} />;
    case 'practices':
      return <OldPracticesStep form={form} page={page} isStillOpen={isStillOpen} />;
    case 'helper':
      return <HelperStep form={form} />;
    case 'whole':
      return ready && <WholeForm form={form} page={page} says={ready} />;
    case 'address':
      return <AddressStep form={form} page={page} />;
    case 'code':
      return <CodeStep form={form} page={page} />;
    case 'confirm':
      return ready && <ConfirmStep form={form} says={ready} />;
    case 'sign':
      return ready && <SignStep form={form} page={page} says={ready} />;
  }
}

function Start({ form, page }: { form: Form; page: OpenPage }) {
  const { t } = useTranslation();
  const { name, phone } = page;
  return (
    <Page title={name}>
      <div aria-hidden="true" className="h-2 rounded-xl bg-act" />
      <h2 className="text-xl font-bold">{t('page.how.title')}</h2>
      <ol className="grid list-decimal gap-2 pl-6">
        {STEPS.map((step) => (
          <li key={step}>{t(`page.how.${step}`, { name })}</li>
        ))}
      </ol>
      <MainButton label={t('form.start')} onClick={form.start} />
      <p>
        {t('page.phone')}{' '}
        <a href={`tel:${phone.replace(/\D/g, '')}`} className="rounded py-1 text-act underline">
          {t('page.call', { phone })}
        </a>
      </p>
      {/* What was typed is still there, one step further. */}
      {form.isTyped && <ClearButton form={form} />}
    </Page>
  );
}
