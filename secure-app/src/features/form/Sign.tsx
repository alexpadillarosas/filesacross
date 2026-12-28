import { useId, useState, type SyntheticEvent } from 'react';
import { useTranslation } from 'react-i18next';
import type { Signature, SignerForm, WrongSignature } from '../../api/forms';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import type { Strokes } from '../../shared/strokes';
import { SignaturePad } from './SignaturePad';
import type { Visit } from './visit';

const METHODS = ['DRAWN', 'TYPED'] as const;

interface SignProps {
  visit: Visit;
  says: SignerForm;
  /** Whether it isn't the Patient. */
  isForSomeoneElse: boolean;
  status: string | undefined;
  onSign: (signature: Signature) => void;
  onBack: () => void;
}

/** Drawn or typed. The server says what is missing, and all of it at once. */
export function Sign({ visit, says, isForSomeoneElse, status, onSign, onBack }: SignProps) {
  const { t } = useTranslation();
  const id = useId();
  const [method, setMethod] = useState<Signature['method']>('DRAWN');
  const [strokes, setStrokes] = useState<Strokes>([]);
  const [typedName, setTypedName] = useState('');
  const [ticked, setTicked] = useState(false);
  const { busy, notSigned, device } = visit;
  const missing = Array.isArray(notSigned) ? (notSigned as readonly WrongSignature[]) : [];
  // Whoever chooses the other way of signing isn't asked for this one any more.
  const isAbout = (one: WrongSignature) =>
    one === 'NOT_CONFIRMED' || (one === 'NOT_DRAWN') === (method === 'DRAWN');
  const isNameWrong = missing.includes('NAME_MISSING') || missing.includes('OTHER_NAME');
  const send = (event: SyntheticEvent) => {
    event.preventDefault();
    if (!busy) {
      onSign(
        method === 'DRAWN'
          ? { method, strokes: strokes.map((stroke) => [...stroke]) }
          : { method, typedName, ticked },
      );
    }
  };
  const texts =
    typeof notSigned === 'string'
      ? [notSigned === 'too-often' ? t(`sign.too-often.${device}`) : t(`sign.${notSigned}`)]
      : missing
          .filter(isAbout)
          .map((one) =>
            one === 'OTHER_NAME' && isForSomeoneElse
              ? t('sign.wrong.OTHER_SIGNER')
              : t(`sign.wrong.${one}`),
          );
  return (
    <Page title={t('sign.title')} status={status}>
      <p>{says.agreement}</p>
      <form onSubmit={send} noValidate className="grid gap-5">
        <fieldset className="grid gap-2">
          <legend className="mb-2 font-semibold">{t('sign.label')}</legend>
          {METHODS.map((one) => (
            <label
              key={one}
              className="flex cursor-pointer items-center gap-3 rounded-xl border border-soft px-4 py-3"
            >
              <input
                type="radio"
                name={id}
                value={one}
                checked={method === one}
                // What is on its way can't change any more.
                disabled={busy && method !== one}
                onChange={() => {
                  setMethod(one);
                }}
                className="size-5 accent-act"
              />
              {t(`sign.${one}`)}
            </label>
          ))}
        </fieldset>
        {method === 'DRAWN' ? (
          <SignaturePad id={`${id}-pad`} strokes={strokes} busy={busy} onDraw={setStrokes} />
        ) : (
          <>
            <div className="grid gap-2">
              <label htmlFor={`${id}-name`} className="font-semibold">
                {t('sign.name')}
              </label>
              <input
                id={`${id}-name`}
                type="text"
                // Never what the last person typed.
                autoComplete="off"
                spellCheck={false}
                readOnly={busy}
                value={typedName}
                onChange={(event) => {
                  setTypedName(event.target.value);
                }}
                aria-describedby={`${id}-news`}
                aria-invalid={isNameWrong}
                className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-xl text-ink"
              />
            </div>
            <label className="flex cursor-pointer items-center gap-3">
              <input
                type="checkbox"
                checked={ticked}
                disabled={busy}
                onChange={(event) => {
                  setTicked(event.target.checked);
                }}
                aria-describedby={`${id}-news`}
                aria-invalid={missing.includes('NOT_TICKED')}
                className="size-5 shrink-0 accent-act"
              />
              {says.ownSignature}
            </label>
          </>
        )}
        <Notice id={`${id}-news`} text={texts.join(' ') || undefined} takesFocus />
        <MainButton label={t(busy ? 'sign.busy' : 'sign.send')} busy={busy} />
      </form>
      <TextButton label={t('sign.back')} busy={busy} onClick={onBack} />
    </Page>
  );
}
