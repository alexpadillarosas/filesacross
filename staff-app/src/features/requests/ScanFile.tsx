import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { lookAtScan, type LookResult, type PaperForm } from '../../api/paperForms';
import { Picture } from '../../shared/Picture';
import { Problem } from '../../shared/Problem';
import { saveFile } from '../../shared/saveFile';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';

interface ScanFileProps {
  practice: string;
  request: string;
  /** Of whoever is signed in. */
  email: string;
  reference: string;
  kind: PaperForm['kind'];
  /** It is drawn here, or saved. */
  onSeen?: () => void;
  onSessionChanged: () => void;
}

/** So that a browser takes it for nothing else. The server says only that it is a file. */
const TYPES: Partial<Record<PaperForm['kind'], string>> = { PNG: 'image/png', JPG: 'image/jpeg' };

/**
 * A scan that came through the checks. A picture is drawn here. A PDF is only ever saved, so that
 * nothing in it can run in this page.
 */
export function ScanFile(props: ScanFileProps) {
  const { practice, request, email, reference, kind, onSeen, onSessionChanged } = props;
  const { t } = useTranslation();
  const limitText = useLimitText('signedForm.limit');
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<
    Exclude<LookResult, { result: 'done' | 'session-changed' }> | { result: 'failed' }
  >();
  const [picture, setPicture] = useState<Blob>();
  const [isSaved, setSaved] = useState(false);
  const closed = useRef<AbortController>(undefined);
  useEffect(
    () => () => {
      closed.current?.abort();
    },
    [],
  );
  const type = TYPES[kind];

  async function open() {
    setBusy(true);
    setProblem(undefined);
    setSaved(false);
    const own = new AbortController();
    closed.current = own;
    const answer = await lookAtScan(practice, request, email, own.signal).catch(
      () => ({ result: 'failed' }) as const,
    );
    if (own.signal.aborted) {
      return;
    }
    setBusy(false);
    if (answer.result === 'session-changed') {
      onSessionChanged();
    } else if (answer.result !== 'done') {
      setProblem(answer);
    } else {
      if (type) {
        setPicture(new Blob([answer.shown], { type }));
      } else {
        save(answer.shown);
      }
    }
  }

  function save(file: Blob) {
    saveFile(file, t('paper.file', { reference, ending: kind.toLowerCase() }));
    setSaved(true);
    onSeen?.();
  }

  return (
    <>
      {!picture && (
        <TextButton
          label={t(busy ? 'paper.opening' : type ? 'paper.show' : 'paper.save')}
          busy={busy}
          onClick={() => void open()}
        />
      )}
      <Problem
        text={
          problem &&
          (problem.result === 'limit' ? limitText(problem) : t(`paper.notOpened.${problem.result}`))
        }
      />
      {picture && (
        <>
          <Picture content={picture} label={t('paper.picture')} onDrawn={onSeen} />
          <TextButton
            label={t('paper.savePicture')}
            onClick={() => {
              save(picture);
            }}
          />
        </>
      )}
      <p aria-live="polite">{isSaved && t('signedForm.saved')}</p>
    </>
  );
}
