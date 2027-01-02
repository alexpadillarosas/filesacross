import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import { MainButton } from '../../../shared/Buttons';
import { Notice } from '../../../shared/Notice';
import { TextField } from '../../../shared/TextField';
import { momentOf } from '../time';
import { namesOf, type People } from './result';
import type { UploadStore, UploadView } from './uploads';

const KINDS = ['FULL', 'SUMMARY'] as const;
/** What belongs to no field. */
const ABOUT_ALL = [
  'no-files',
  'refused',
  'waiting',
  'unfinished',
  'files-changed',
  'not-sent',
  'too-busy',
] as const;

interface SendFormProps {
  view: UploadView;
  store: UploadStore;
  people: People;
  /** Then the two choices are about what is asked for now, and not about the whole record. */
  isForMore: boolean;
}

/** What the button says that sends them. Other sentences name it. */
export function useSendLabel({ known, files }: UploadView) {
  const { t } = useTranslation();
  return typeof known !== 'string' && known.adding
    ? t('upload.adding.send', { count: Math.max(1, files.length) })
    : t('upload.send');
}

/** Who sends the files, and what they are. Then they become one delivery. */
export function SendForm({ view, store, people, isForMore }: SendFormProps) {
  const { t } = useTranslation();
  const { practice } = people;
  const { sending, problems, kind, known } = view;
  const isTimeOver = typeof known !== 'string' && known.timeOver;
  const missing = typeof known === 'string' ? undefined : known.adding?.missing.length;
  const isAdding = missing !== undefined;
  const button = useSendLabel(view);
  const id = useId();
  const words = isForMore ? 'upload.forMore' : 'upload';
  const confirmed = view.files.filter(({ state }) => state === 'confirmed');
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
      {!isAdding && (
        // No fieldset: see WhoSigns.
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
                <span className="font-semibold">{t(`${words}.${one}`)}</span>
                <span>{t(`${words}.what.${one}`, practice)}</span>
              </span>
            </label>
          ))}
          <Notice
            id={`${id}-problem`}
            text={
              problems.includes('kind-missing')
                ? t(isForMore ? 'upload.forMore.kind-missing' : 'upload.problem.kind-missing')
                : undefined
            }
          />
          <p id={`${id}-summary`} aria-live="polite">
            {kind === 'SUMMARY' && t(`${words}.summary`, practice)}
          </p>
        </div>
      )}
      {confirmed.length > 0 && (
        <p>
          {t('upload.whose.sending', {
            ...namesOf(people),
            count: confirmed.length,
            files: new Intl.ListFormat('en-AU').format(confirmed.map(({ name }) => name)),
          })}
        </p>
      )}
      {ABOUT_ALL.map(
        (one) =>
          problems.includes(one) && (
            <Notice
              key={one}
              text={t(
                one === 'refused' && isTimeOver
                  ? 'upload.problem.refusedOver'
                  : isAdding && (one === 'no-files' || one === 'not-sent')
                    ? `upload.adding.${one}`
                    : `upload.problem.${one}`,
                { button, count: missing ?? 1 },
              )}
            />
          ),
      )}
      {problems.includes('send-limit') && (
        <Notice
          text={t('upload.problem.send-limit', {
            ...practice,
            time: view.sendAt === undefined ? '' : momentOf(view.sendAt),
          })}
        />
      )}
      {isAdding && missing > 1 && <p>{t('upload.adding.all')}</p>}
      <MainButton
        label={
          sending
            ? t(isAdding ? 'upload.adding.sending' : 'upload.sending', {
                count: view.files.length,
              })
            : button
        }
        busy={sending}
      />
    </form>
  );
}
