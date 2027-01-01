import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import { MainButton } from '../../../shared/Buttons';
import { Notice } from '../../../shared/Notice';
import { TextField } from '../../../shared/TextField';
import { momentOf } from '../time';
import type { UploadStore, UploadView } from './uploads';

const KINDS = ['FULL', 'SUMMARY'] as const;
/** What belongs to no field. */
const ABOUT_ALL = [
  'no-files',
  'refused',
  'unfinished',
  'files-changed',
  'not-sent',
  'too-busy',
] as const;

interface SendFormProps {
  view: UploadView;
  store: UploadStore;
  practice: SentRequest['practice'];
}

/** Who sends the files, and what they are. Then they become one delivery. */
export function SendForm({ view, store, practice }: SendFormProps) {
  const { t } = useTranslation();
  const { sending, problems, kind } = view;
  const id = useId();
  return (
    <form
      noValidate
      className="grid gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!sending) {
          store.send();
        }
      }}
    >
      <TextField
        label={t('upload.name')}
        value={view.name}
        onChange={store.setName}
        readOnly={sending}
        problem={
          problems.includes('name-too-long')
            ? t('upload.problem.name-too-long')
            : problems.includes('name-missing')
              ? t('upload.problem.name-missing')
              : undefined
        }
      />
      {/* No fieldset: see WhoSigns. */}
      <div
        role="radiogroup"
        aria-labelledby={`${id}-label`}
        aria-invalid={problems.includes('kind-missing')}
        aria-describedby={`${id}-problem ${id}-summary`}
        className="grid gap-2"
      >
        <p id={`${id}-label`} className="font-semibold">
          {t('upload.kind')}
        </p>
        {KINDS.map((one) => (
          <label
            key={one}
            className="flex cursor-pointer items-center gap-3 rounded-xl border border-soft px-4 py-3"
          >
            <input
              type="radio"
              name={id}
              value={one}
              checked={kind === one}
              disabled={sending && kind !== one}
              onChange={() => {
                store.setKind(one);
              }}
              className="size-5 shrink-0 accent-act"
            />
            <span className="grid">
              <span className="font-semibold">{t(`upload.${one}`)}</span>
              <span>{t(`upload.what.${one}`)}</span>
            </span>
          </label>
        ))}
        <Notice
          id={`${id}-problem`}
          text={problems.includes('kind-missing') ? t('upload.problem.kind-missing') : undefined}
        />
        <p id={`${id}-summary`} aria-live="polite">
          {kind === 'SUMMARY' && t('upload.summary', practice)}
        </p>
      </div>
      {ABOUT_ALL.map(
        (one) => problems.includes(one) && <Notice key={one} text={t(`upload.problem.${one}`)} />,
      )}
      {problems.includes('send-limit') && (
        <Notice
          text={t('upload.problem.send-limit', {
            ...practice,
            time: view.sendAt === undefined ? '' : momentOf(view.sendAt),
          })}
        />
      )}
      <MainButton label={t(sending ? 'upload.sending' : 'upload.send')} busy={sending} />
    </form>
  );
}
