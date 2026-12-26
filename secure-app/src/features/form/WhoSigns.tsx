import { useId, type SyntheticEvent } from 'react';
import { useTranslation } from 'react-i18next';
import type { Authority, SignsFor, TypedSigner, WrongSigner } from '../../api/forms';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { TextField } from '../../shared/TextField';
import { useFirstWrong } from './useFirstWrong';
import type { Visit } from './visit';

const AUTHORITIES: readonly Authority[] = ['PARENT', 'GUARDIAN', 'ATTORNEY', 'OTHER'];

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
  const noAuthority = wrong('AUTHORITY_MISSING');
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
        {/* No fieldset: Safari doesn't break the lines of a long legend anew when the page gets narrower. */}
        <div
          role="radiogroup"
          aria-labelledby={`${id}-label`}
          aria-invalid={noAuthority !== undefined}
          aria-describedby={`${id}-problem`}
          className="grid gap-2"
        >
          <p id={`${id}-label`} className="font-semibold">
            {t('who.authority', { name })}
          </p>
          {AUTHORITIES.map((one) => (
            <label
              key={one}
              className="flex cursor-pointer items-center gap-3 rounded-xl border border-soft px-4 py-3"
            >
              <input
                type="radio"
                name={id}
                value={one}
                checked={typed.authority === one}
                // What is on its way can't change any more.
                disabled={busy && typed.authority !== one}
                onChange={() => {
                  type({ authority: one });
                }}
                className="size-5 shrink-0 accent-act"
              />
              {t(`who.${one}`)}
            </label>
          ))}
          <Notice id={`${id}-problem`} text={noAuthority} />
        </div>
        {typed.authority === 'OTHER' && (
          <TextField
            label={t('who.words')}
            help={t('who.wordsHelp')}
            value={typed.words ?? ''}
            onChange={(words) => {
              type({ words });
            }}
            readOnly={busy}
            problem={wrong(
              'AUTHORITY_WORDS_MISSING',
              'AUTHORITY_WORDS_TOO_LONG',
              'AUTHORITY_WORDS_LIKE_NUMBER',
            )}
          />
        )}
        <Notice text={problem && t('who.not-sent')} />
        <MainButton label={t(busy ? 'who.busy' : 'who.next')} busy={busy} />
      </form>
      <TextButton label={t('read.wrong')} busy={busy} onClick={onWrong} />
    </Page>
  );
}
