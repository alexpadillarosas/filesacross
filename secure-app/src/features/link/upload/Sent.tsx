import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import type { UploadedFiles } from '../../../api/uploads';
import { Lines } from '../../../shared/Lines';
import { Notice } from '../../../shared/Notice';
import { sizeOf } from './size';

const when = (at: string) =>
  new Intl.DateTimeFormat('en-AU', { dateStyle: 'full', timeStyle: 'short' }).format(
    Date.parse(at),
  );

interface SentProps {
  sent: NonNullable<UploadedFiles['sent']>;
  files: UploadedFiles['files'];
  /** The names of those that were chosen on this page and came too late. */
  notSent: string[];
  practice: SentRequest['practice'];
  /** Whether it was sent on this page just now. */
  isNews: boolean;
}

/** What was sent. It doesn't say that the other practice has it, because nobody checked it yet. */
export function Sent({ sent, files, notSent, practice, isNews }: SentProps) {
  const { t } = useTranslation();
  return (
    <>
      <Notice takesFocus={isNews} text={t('upload.sent')} />
      <Lines
        lines={[
          { label: t('upload.sentAt'), value: when(sent.at) },
          { label: t('upload.sentBy'), value: sent.name },
          { label: t('upload.kindSent'), value: t(`upload.${sent.kind}`) },
        ]}
      />
      {files.length > 0 && (
        <ul aria-label={t('upload.files')} className="grid gap-1">
          {files.map(({ id, name, size }) => (
            <li key={id}>
              <bdi>{name}</bdi> ({sizeOf(size)})
            </li>
          ))}
        </ul>
      )}
      {notSent.length > 0 && (
        <Notice
          text={t('upload.notSent', {
            ...practice,
            files: new Intl.ListFormat('en-AU').format(notSent),
          })}
        />
      )}
      <p>{t('upload.question', practice)}</p>
    </>
  );
}
