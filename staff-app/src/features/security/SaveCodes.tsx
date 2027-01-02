import { useContext, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { confirmCodes, type NewCodes } from '../../api/recoveryCodes';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { dateOf, TimeZone } from '../../shared/times';

interface SaveCodesProps {
  made: NewCodes;
  /** Whether the earlier codes have stopped working already. */
  earlierGone?: boolean;
  onEnd: (result: 'saved' | 'replaced' | 'session-changed') => void;
}

/** Shows new recovery codes, once. They work only after the person says that they are saved. */
export function SaveCodes({ made, earlierGone = false, onEnd }: SaveCodesProps) {
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  const [saved, setSaved] = useState(false);
  const [copied, setCopied] = useState<'copied' | 'copyFailed'>();
  const [reason, setReason] = useState<'notSaved' | 'problem'>();
  const [busy, setBusy] = useState(false);

  // On paper or in a file, nobody would know later what these letters are.
  const owner = t('recovery.owner', {
    email: made.email,
    date: dateOf(made.madeAt, i18n.language, timeZone),
  });

  async function copy() {
    setCopied(undefined);
    try {
      await navigator.clipboard.writeText(
        [t('recovery.copyTitle'), owner, '', ...made.codes].join('\n'),
      );
      setCopied('copied');
    } catch {
      setCopied('copyFailed');
    }
  }

  async function confirm() {
    if (!saved) {
      setReason('notSaved');
      return;
    }
    setBusy(true);
    setReason(undefined);
    const result = await confirmCodes(made.set).catch(() => 'problem' as const);
    if (result === 'problem') {
      setBusy(false);
      setReason(result);
      return;
    }
    onEnd(result);
  }

  const texts = { copied: t('recovery.copied'), copyFailed: t('recovery.copyFailed') };
  const reasons = { notSaved: t('recovery.notSaved'), problem: t('status.problem') };
  return (
    <>
      <p>{t('recovery.once')}</p>
      {earlierGone && <p className="print:hidden">{t('recovery.earlierGone')}</p>}
      <p className="break-words font-semibold">{owner}</p>
      <ol
        aria-label={t('recovery.list')}
        className="grid gap-1 rounded-xl border border-line px-4 py-3 font-mono text-sm font-semibold"
      >
        {made.codes.map((code) => (
          <li key={code}>{code}</li>
        ))}
      </ol>
      <div className="flex flex-wrap gap-x-6 print:hidden">
        <TextButton label={t('recovery.copy')} onClick={() => void copy()} />
        <TextButton
          label={t('recovery.print')}
          onClick={() => {
            window.print();
          }}
        />
      </div>
      <form
        noValidate
        className="grid gap-5 print:hidden"
        onSubmit={(event) => {
          event.preventDefault();
          if (!busy) {
            void confirm();
          }
        }}
      >
        <p aria-live="polite" className="text-sm">
          {copied && texts[copied]}
        </p>
        <Tick
          label={t('recovery.saved')}
          checked={saved}
          onChange={setSaved}
          wrong={reason === 'notSaved'}
        />
        <Problem text={reason && reasons[reason]} />
        <MainButton label={t(busy ? 'recovery.sending' : 'recovery.submit')} busy={busy} />
      </form>
    </>
  );
}
