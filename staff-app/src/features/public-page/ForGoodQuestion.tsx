import { useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { MainButton } from '../../shared/MainButton';
import { TextButton } from '../../shared/TextButton';

interface ForGoodQuestionProps {
  /** The whole one, as people read it. */
  address: string;
  /** What its button does. */
  yes: string;
  busy: boolean;
  onYes: () => void;
  onNo: () => void;
}

/** Nobody can give an address back, so a press that takes one is asked about first. */
export function ForGoodQuestion({ address, yes, busy, onYes, onNo }: ForGoodQuestionProps) {
  const { t } = useTranslation();
  const question = useRef<HTMLHeadingElement>(null);
  useLayoutEffect(() => {
    question.current?.focus();
  }, []);
  return (
    <div className="grid gap-3 rounded-xl border border-line px-4 py-3">
      <h3 ref={question} tabIndex={-1} className="font-semibold outline-none">
        {t('publicPage.takeQuestion')}
      </h3>
      <p className="text-lg font-bold wrap-anywhere">{address}</p>
      <p>{t('publicPage.takeEffect')}</p>
      <MainButton label={busy ? t('publicPage.busy') : yes} busy={busy} onClick={onYes} />
      <TextButton label={t('publicPage.takeNo')} busy={busy} onClick={onNo} />
    </div>
  );
}
