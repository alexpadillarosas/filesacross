import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import { ChoiceButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { TextField } from '../../shared/TextField';
import { WhyTheySign } from '../../shared/WhyTheySign';
import { StepPage } from './StepPage';
import type { Form } from './useForm';
import { useWrong } from './useWrong';

interface StepProps {
  form: Form;
}

const WAYS = ['me', 'other'] as const;

/** Whether somebody else signs decides what is asked after it. */
export function WhomStep({ form }: StepProps) {
  const { t } = useTranslation();
  const { whom } = form.state.typed;
  return (
    <StepPage form={form} title={t('form.whom.title')}>
      <p>{t('form.whom.help')}</p>
      {whom && <p>{t('form.whom.chosen', { whom: t(`form.whom.chosenAs.${whom}`) })}</p>}
      <div className="grid gap-3 sm:grid-cols-2">
        {WAYS.map((one) => (
          <ChoiceButton
            key={one}
            label={t(`form.whom.${one}`)}
            busy={form.state.isBusy}
            onClick={() => {
              form.choose(one);
            }}
          />
        ))}
      </div>
    </StepPage>
  );
}

export function PersonStep({ form }: StepProps) {
  const { t } = useTranslation();
  const { typed, wrong, isBusy } = form.state;
  const problem = useWrong(wrong);
  const whom = typed.whom ?? 'me';
  return (
    <StepPage
      form={form}
      title={t(`form.person.title.${whom}`)}
      onNext={() => {
        form.next();
      }}
    >
      <TextField
        label={t(`form.person.name.${whom}`)}
        value={typed.name}
        onChange={(name) => {
          form.type({ name });
        }}
        readOnly={isBusy}
        problem={problem('NAME')}
      />
      <TextField
        label={t(`form.person.dateOfBirth.${whom}`)}
        help={t('form.person.dateHelp')}
        value={typed.dateOfBirth}
        onChange={(dateOfBirth) => {
          form.type({ dateOfBirth });
        }}
        readOnly={isBusy}
        problem={problem('DATE_OF_BIRTH')}
      />
      <TextField
        label={t(`form.person.previousName.${whom}`)}
        help={t('form.person.previousHelp')}
        value={typed.previousName}
        onChange={(previousName) => {
          form.type({ previousName });
        }}
        readOnly={isBusy}
        problem={problem('PREVIOUS_NAME')}
      />
    </StepPage>
  );
}

export function ContactStep({ form }: StepProps) {
  const { t } = useTranslation();
  const { typed, isBusy } = form.state;
  const isForOther = typed.whom === 'other';
  return (
    <StepPage
      form={form}
      title={t(`form.contact.title.${isForOther ? 'other' : 'me'}`)}
      onNext={() => {
        form.next();
      }}
    >
      {isForOther ? <BothContacts form={form} /> : <OwnContact form={form} whose="" />}
      {isForOther && <WhyTheySignHere form={form} name={typed.name} isBusy={isBusy} />}
    </StepPage>
  );
}

/** Of whoever is at the page. An email address is always needed (D-31), and a phone number isn't. */
function OwnContact({ form, whose }: StepProps & { whose: '' | 'SIGNER_' }) {
  const { t } = useTranslation();
  const { typed, wrong, isBusy } = form.state;
  const problem = useWrong(wrong);
  return (
    <>
      <TextField
        label={t('form.contact.email')}
        kind="email"
        value={typed.email}
        onChange={(email) => {
          form.type({ email });
        }}
        readOnly={isBusy}
        problem={problem(`${whose}EMAIL`)}
      />
      <TextField
        label={t('form.contact.phone')}
        help={t('form.contact.phoneHelp')}
        kind="tel"
        value={typed.phone}
        onChange={(phone) => {
          form.type({ phone });
        }}
        readOnly={isBusy}
        problem={problem(`${whose}PHONE`)}
      />
    </>
  );
}

function BothContacts({ form }: StepProps) {
  const { t } = useTranslation();
  const id = useId();
  const { typed, wrong, isBusy } = form.state;
  const problem = useWrong(wrong);
  const noContact = problem('CONTACT');
  const contact = { ids: `${id}-help ${id}-problem`, isWrong: noContact !== undefined };
  return (
    <>
      <h2 className="text-xl font-bold">{t('form.contact.them')}</h2>
      <p id={`${id}-help`}>{t('form.contact.theirHelp')}</p>
      <TextField
        label={t('form.contact.theirEmail')}
        kind="email"
        value={typed.theirEmail}
        onChange={(theirEmail) => {
          form.type({ theirEmail });
        }}
        readOnly={isBusy}
        problem={problem('EMAIL')}
        shared={contact}
      />
      <TextField
        label={t('form.contact.theirPhone')}
        kind="tel"
        value={typed.theirPhone}
        onChange={(theirPhone) => {
          form.type({ theirPhone });
        }}
        readOnly={isBusy}
        problem={problem('PHONE')}
        shared={contact}
      />
      <Notice id={`${id}-problem`} text={noContact} />
      <h2 className="text-xl font-bold">{t('form.contact.you')}</h2>
      <p>{t('form.contact.youHelp', { name: typed.name })}</p>
      <TextField
        label={t('form.contact.name')}
        value={typed.signer}
        onChange={(signer) => {
          form.type({ signer });
        }}
        readOnly={isBusy}
        problem={problem('SIGNER_NAME')}
      />
      <OwnContact form={form} whose="SIGNER_" />
    </>
  );
}

function WhyTheySignHere({ form, name, isBusy }: StepProps & { name: string; isBusy: boolean }) {
  const { typed, wrong } = form.state;
  const problem = useWrong(wrong);
  return (
    <WhyTheySign
      name={name}
      authority={typed.authority}
      words={typed.words}
      onType={form.type}
      readOnly={isBusy}
      noAuthority={problem('AUTHORITY')}
      wrongWords={problem('AUTHORITY_WORDS')}
    />
  );
}

/** Only when the Patient signs. */
export function HelperStep({ form }: StepProps) {
  const { t } = useTranslation();
  const { typed, wrong, isBusy } = form.state;
  const problem = useWrong(wrong);
  return (
    <StepPage
      form={form}
      title={t('form.helper.title')}
      onNext={() => {
        form.next();
      }}
    >
      <p>{t('form.helper.help')}</p>
      <label className="flex cursor-pointer items-center gap-3">
        <input
          type="checkbox"
          checked={typed.isHelped}
          disabled={isBusy}
          onChange={(event) => {
            form.type({ isHelped: event.target.checked });
          }}
          className="size-5 shrink-0 accent-act"
        />
        {t('form.helper.tick')}
      </label>
      {typed.isHelped && (
        <TextField
          label={t('form.helper.name')}
          value={typed.helper}
          onChange={(helper) => {
            form.type({ helper });
          }}
          readOnly={isBusy}
          problem={problem('HELPER')}
        />
      )}
    </StepPage>
  );
}
