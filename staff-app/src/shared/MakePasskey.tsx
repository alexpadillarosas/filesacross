import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  makePasskey,
  startPasskey,
  type NewPasskeyQuestion,
  type Refusal,
  type Where,
} from '../api/passkeys';
import { digitsOf } from './code';
import { Field } from './Field';
import { MainButton } from './MainButton';
import { Problem } from './Problem';
import { isComplete, NOTHING_TYPED, ProofFields } from './ProofFields';
import { TextButton } from './TextButton';
import { usePasskeyText, type PasskeyReason } from './usePasskeyText';

export interface MadePasskey {
  id: string;
  name: string;
}

interface MakePasskeyProps {
  where: Where;
  /** What the person shows first. A link is enough by itself. */
  proof: 'password' | 'passkey' | 'none';
  /** The second step takes the place of the first one. */
  onStep: (step: 'name' | 'device') => void;
  onMade: (passkey: MadePasskey) => void;
  /** With "problem", the server perhaps kept it although no answer came. */
  onEnd: (reason: Refusal | 'problem') => void;
  /** Not while the device or the server is asked, because then it goes on. */
  onBack?: () => void;
}

/** As the server counts them. */
const LONGEST_NAME = 60;

/** A name for the device, then a press for the device itself: browsers want one just before it. */
export function MakePasskey({ where, proof, onStep, onMade, onEnd, onBack }: MakePasskeyProps) {
  const { t } = useTranslation();
  const textOf = usePasskeyText();
  const [name, setName] = useState('');
  const [typed, setTyped] = useState(NOTHING_TYPED);
  const [question, setQuestion] = useState<NewPasskeyQuestion>();
  /** Another name needs no other question, so nobody confirms twice. */
  const [naming, setNaming] = useState(true);
  const [reason, setReason] = useState<PasskeyReason>();
  const [busy, setBusy] = useState(false);

  const back = onBack && <TextButton label={t('newPassword.back')} busy={busy} onClick={onBack} />;

  function backToName(why?: PasskeyReason) {
    setNaming(true);
    setReason(why);
    onStep('name');
  }
  function onToDevice() {
    setNaming(false);
    setReason(undefined);
    onStep('device');
  }

  async function start() {
    // Before a passkey or a code is used up.
    const length = Array.from(name.trim()).length;
    if (length === 0 || length > LONGEST_NAME) {
      setReason(length === 0 ? 'name-missing' : 'name-too-long');
      return;
    }
    if (question) {
      onToDevice();
      return;
    }
    if (proof === 'password' && !isComplete(typed)) {
      setReason('incomplete');
      return;
    }
    setBusy(true);
    setReason(undefined);
    const answer = await startPasskey(
      where,
      name,
      proof === 'password' ? { ...typed, code: digitsOf(typed.code) } : undefined,
    ).catch(() => 'problem' as const);
    setBusy(false);
    if (typeof answer === 'object') {
      // It isn't needed any more, and each code works only once.
      setTyped(NOTHING_TYPED);
      setQuestion(answer);
      onToDevice();
      return;
    }
    if (
      answer === 'session-changed' ||
      answer === 'link-refused' ||
      answer === 'passkeys-full' ||
      answer === 'list-changed'
    ) {
      onEnd(answer);
      return;
    }
    setReason(answer);
    if (answer === 'refused' || answer === 'problem') {
      setTyped({ ...typed, code: '' });
    }
  }

  async function make(asked: NewPasskeyQuestion) {
    setBusy(true);
    setReason(undefined);
    const answer = await makePasskey(where, name, asked).catch(() => 'problem' as const);
    setBusy(false);
    if (typeof answer === 'object') {
      onMade({ id: answer.id, name: name.trim() });
      return;
    }
    switch (answer) {
      case 'cancelled':
      case 'present':
      case 'unsupported':
      case 'other-address':
        setReason(answer);
        return;
      case 'refused':
        setQuestion(undefined);
        backToName('too-late');
        return;
      default:
        onEnd(answer);
    }
  }

  if (question && !naming) {
    return (
      <section className="grid gap-5">
        <p>{t('passkeys.deviceHelp')}</p>
        <p>{t('passkeys.deviceWhere')}</p>
        <Problem text={reason && textOf(reason)} takesFocus />
        <MainButton
          label={t(busy ? 'passkeys.waiting' : 'passkeys.make')}
          busy={busy}
          onClick={() => void make(question)}
        />
        <TextButton
          label={t('passkeys.otherName')}
          busy={busy}
          onClick={() => {
            backToName();
          }}
        />
        {back}
      </section>
    );
  }
  const aboutName = reason === 'name-missing' || reason === 'name-too-long';
  return (
    <form
      noValidate
      className="grid gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void start();
        }
      }}
    >
      <Field
        kind="text"
        label={t('passkeys.name')}
        help={t('passkeys.nameHelp')}
        autoComplete="off"
        value={name}
        onChange={setName}
        problem={aboutName ? textOf(reason) : undefined}
        readOnly={busy}
      />
      {proof === 'password' && !question && (
        <ProofFields typed={typed} onChange={setTyped} incomplete={reason === 'incomplete'} />
      )}
      {proof === 'passkey' && !question && <p>{t('passkeys.confirmHelp')}</p>}
      <Problem text={reason && !aboutName ? textOf(reason) : undefined} />
      <MainButton label={t(busy ? 'passkeys.waiting' : 'passkeys.next')} busy={busy} />
      {back}
    </form>
  );
}
