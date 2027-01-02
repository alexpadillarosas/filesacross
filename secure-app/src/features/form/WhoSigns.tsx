import { useId, type SyntheticEvent } from 'react';
import { useTranslation } from 'react-i18next';
import type { SignsFor, TypedSigner, WrongSigner } from '../../api/forms';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { TextField } from '../../shared/TextField';
import { WhyTheySign } from '../../shared/WhyTheySign';
import { useFirstWrong } from '../../shared/useFirstWrong';
import type { Visit } from './visit';

interface WhoSignsProps {
  visit: Visit;
  signsFor: SignsFor;
  typed: TypedSigner;
  /** Whether a change by Staff is why it is shown. */
  isNews: boolean;
  status: string | undefined;
  onType: (typed: TypedSigner) => void;
  onNext: () => void;
  onWrong: () => void;
}

/** Whoever signs for the Patient says who that is, before the form can be read. */
export function WhoSigns(props: WhoSignsProps) {
  const { visit, signsFor, typed, isNews, status, onType, onNext, onWrong } = props;
  const { t } = useTranslation();
  const id = useId();
  const { busy, changes, problem, wrongSigner } = visit;
  const place = useFirstWrong(wrongSigner);
  const { name, born } = signsFor;
  const wrong = (...these: WrongSigner[]) => {
    const found = these.find((one) => wrongSigner.includes(one));
    return found && t(`who.wrong.${found}`);
  };
  const type = (part: Partial<TypedSigner>) => {
    onType({ ...typed, ...part });
  };
  const send = (event: SyntheticEvent) => {
    event.preventDefault();
    onNext();
  };
  const noContact = wrong('CONTACT_MISSING');
  const contact = {
    ids: `${id}-contact ${id}-no-contact`,
    isWrong: noContact !== undefined,
  };
  return (
    <Page title={t('who.title')} status={status} startsAtNotice={isNews}>
      <Notice text={changes > 0 ? t('who.changed') : undefined} time={changes} takesFocus />
      <p>{t('who.help', { name, born })}</p>
      <form ref={place} onSubmit={send} noValidate className="grid gap-5">
        <TextField
          label={t('who.name')}
          value={typed.name}
          onChange={(name) => {
            type({ name });
          }}
          readOnly={busy}
          problem={wrong('NAME_MISSING', 'NAME_TOO_LONG', 'NAME_LIKE_NUMBER', 'NAME_OTHER_SIGNS')}
        />
        <p id={`${id}-contact`}>{t('who.contactHelp')}</p>
        <TextField
          label={t('who.phone')}
          kind="tel"
          value={typed.phone}
          onChange={(phone) => {
            type({ phone });
          }}
          readOnly={busy}
          problem={wrong('PHONE_WRONG')}
          shared={contact}
        />
        <TextField
          label={t('who.email')}
          kind="email"
          value={typed.email}
          onChange={(email) => {
            type({ email });
          }}
          readOnly={busy}
          problem={wrong('EMAIL_WRONG')}
          shared={contact}
        />
        <Notice id={`${id}-no-contact`} text={noContact} />
        <WhyTheySign
          name={name}
          authority={typed.authority}
          words={typed.words}
          onType={type}
          readOnly={busy}
          noAuthority={wrong('AUTHORITY_MISSING')}
          wrongWords={wrong(
            'AUTHORITY_WORDS_MISSING',
            'AUTHORITY_WORDS_TOO_LONG',
            'AUTHORITY_WORDS_LIKE_NUMBER',
          )}
        />
        <Notice text={problem && t('who.not-sent')} />
        <MainButton label={t(busy ? 'who.busy' : 'who.next')} busy={busy} />
      </form>
      <TextButton label={t('read.wrong')} busy={busy} onClick={onWrong} />
    </Page>
  );
}
