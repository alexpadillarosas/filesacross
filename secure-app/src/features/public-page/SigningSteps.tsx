import { useTranslation } from 'react-i18next';
import type { PublicForm } from '../../api/publicForms';
import type { OpenPage } from '../../api/publicPages';
import { Page } from '../../layout/Page';
import { TextButton } from '../../shared/Buttons';
import { CodeForm } from '../../shared/CodeForm';
import { Confirm } from '../../shared/Confirm';
import { Notice } from '../../shared/Notice';
import { Sign } from '../../shared/Sign';
import { ClearButton } from './ClearEverything';
import { addressOf, isAsked, isConfirmed, type Trouble } from './form';
import { StepPage } from './StepPage';
import type { Form } from './useForm';

interface StepProps {
  form: Form;
  page: OpenPage;
}

interface ReadyProps {
  form: Form;
  /** The form that was read. */
  says: PublicForm;
}

/** What is said when something after the whole form led no further. */
function useTrouble(phone: string) {
  const { t } = useTranslation();
  return (trouble: Trouble | undefined): string | undefined => {
    switch (trouble?.is) {
      case undefined:
      case 'missing':
        return undefined;
      case 'limit':
        return t('form.address.limit', { phone });
      case 'not-asked':
        return t('link.ask.not-sent');
      case 'not-a-code':
        return t('link.code.not-a-code');
      case 'wrong-code':
        return t('form.code.wrong');
      case 'blocked':
        return trouble.minutes === 60
          ? t('form.code.blocked', { phone })
          : t('form.code.blockedFor', { count: trouble.minutes, phone });
      case 'not-entered':
        return t('link.code.not-sent');
      case 'unsure':
        return t('form.sign.unsure');
      case 'too-many-tries':
        return t('form.sign.too-many-tries', { phone });
      case 'too-busy': {
        const count = trouble.wait;
        switch (trouble.about) {
          case 'ask':
            return t('form.address.too-busy', { count });
          case 'enter':
            return t('form.too-busy', { count });
          case 'sign':
            return t('form.sign.too-busy', { count });
        }
      }
    }
  };
}

/** Whoever typed it wrong would wait for a code that never comes, so it is seen in large text. */
export function AddressStep({ form, page }: StepProps) {
  const { t } = useTranslation();
  const say = useTrouble(page.phone);
  const { typed, signing } = form.state;
  const isDone = isConfirmed(form.state);
  return (
    <StepPage
      form={form}
      title={t('form.address.title')}
      news={signing.isCodeNeeded ? t('form.address.again') : undefined}
      trouble={say(signing.trouble)}
      next={t(isDone ? 'form.next' : 'form.address.send')}
      onNext={() => {
        form.next();
      }}
    >
      <p className="text-3xl font-bold">{addressOf(typed)}</p>
      <p>{t(isDone ? 'form.address.confirmed' : 'form.address.question')}</p>
      {!isDone && (
        <p>
          {t('form.address.why')} {t('form.code.most', { count: page.codesPerHour })}
        </p>
      )}
      {!isDone && isAsked(form.state) && (
        <TextButton label={t('link.ask.have')} onClick={form.toCode} />
      )}
      <TextButton
        label={t('form.address.correct')}
        about={t('form.address.title')}
        onClick={() => {
          form.correct('contact');
        }}
      />
    </StepPage>
  );
}

/** It never says whether a code was sent, only what happens if the address is right. */
export function CodeStep({ form, page }: StepProps) {
  const { t } = useTranslation();
  const { phone } = page;
  const say = useTrouble(phone);
  const { typed, signing } = form.state;
  const { asked, doing, trouble } = signing;
  const isAboutAsking =
    trouble?.is === 'limit' ||
    trouble?.is === 'not-asked' ||
    (trouble?.is === 'too-busy' && trouble.about === 'ask');
  const aboutCode = isAboutAsking ? undefined : trouble;
  // Empty while another one is asked for, so that the same words are read aloud again.
  const news =
    doing === 'ask'
      ? t('link.ask.busy')
      : asked && asked.times > 1 && !trouble
        ? t('form.code.asked')
        : undefined;
  return (
    <Page title={t('form.code.title')} hasStatus={false}>
      <p className="text-xl font-bold">{addressOf(typed)}</p>
      <CodeForm
        rememberDays={0}
        busy={doing === 'enter'}
        problem={say(aboutCode)}
        isRefused={aboutCode?.is === 'wrong-code' || aboutCode?.is === 'not-a-code'}
        news={aboutCode}
        onEnter={form.enterCode}
        button={t('form.code.enter')}
      >
        {t('form.code.keep')}
      </CodeForm>
      <p>
        {t('form.code.arrives')} {asked && t('form.code.life', { count: asked.minutes })}{' '}
        {asked && t('form.code.most', { count: asked.codesPerHour })}{' '}
        {t('form.code.none', { phone })}
      </p>
      <TextButton
        label={t('form.code.another')}
        busy={doing !== undefined}
        onClick={form.sendAnotherCode}
      />
      <p role="status" className={news ? undefined : 'sr-only'}>
        {news}
      </p>
      <Notice text={isAboutAsking ? say(trouble) : undefined} />
      <TextButton label={t('form.back')} onClick={form.back} />
      <ClearButton form={form} />
    </Page>
  );
}

export const ConfirmStep = ({ form, says }: ReadyProps) => (
  <Confirm
    says={says}
    isForSomeoneElse={form.state.typed.whom === 'other'}
    status={undefined}
    onYes={form.confirm}
    onNo={form.toWhole}
  >
    <ClearButton form={form} />
  </Confirm>
);

export function SignStep({ form, page, says }: StepProps & ReadyProps) {
  const { t } = useTranslation();
  const say = useTrouble(page.phone);
  const { isBusy, signing } = form.state;
  const { trouble } = signing;
  return (
    <Sign
      says={says}
      busy={isBusy}
      missing={trouble?.is === 'missing' ? trouble.missing : []}
      otherName={t('form.sign.otherName')}
      problem={say(trouble)}
      status={undefined}
      onSign={form.sign}
      onBack={form.toWhole}
    >
      <ClearButton form={form} />
    </Sign>
  );
}

/** Nothing of the form is here any more, so nobody who comes next learns whose it was. */
export function Signed({ page, as }: { page: OpenPage; as: 'now' | 'before' }) {
  const { t } = useTranslation();
  const { name: practice, phone } = page;
  return as === 'before' ? (
    <Page title={t('form.signed.beforeTitle', { practice })}>
      <p>{t('form.signed.before', { phone })}</p>
    </Page>
  ) : (
    <Page title={t('form.signed.title', { practice })}>
      <p>{t('form.signed.text')}</p>
    </Page>
  );
}
