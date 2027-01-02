import { useRef } from 'react';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import { Page } from '../../../layout/Page';
import { Lines } from '../../../shared/Lines';
import { Invitation } from './Invitation';
import type { Missing, SentRecord } from './record';
import { reasonOf } from './Refused';
import type { Words } from './result';
import { sizeOf } from './size';

/** With its day, unless that is today. */
const when = (at: string) => {
  const date = new Date(at);
  const isToday = date.toDateString() === new Date().toDateString();
  return new Intl.DateTimeFormat('en-AU', {
    timeStyle: 'short',
    ...(!isToday && { dateStyle: 'medium' }),
  }).format(date);
};

const labelOf = (t: Words, { name, why }: Missing) =>
  name ??
  t(
    why === 'OTHER_PERSON' || why === 'SEVERAL_PEOPLE'
      ? 'upload.nameless'
      : 'upload.received.oneFile',
  );

interface ReceivedProps {
  practice: SentRequest['practice'];
  /** Unknown after the page was loaded again, and once the time of the visit is over. */
  record: SentRecord | undefined;
  missing: Missing[];
  /** For the question at the end, which is only asked once. */
  invitation: { link: string; address: string } | undefined;
}

/** The practice has the files. The link has ended, so this is the last page. */
export function Received({ practice, record, missing, invitation }: ReceivedProps) {
  const { t } = useTranslation();
  const end = useRef<HTMLParagraphElement>(null);
  return (
    <Page title={t('upload.received.title')}>
      <p>
        {record
          ? t('upload.received.text', { practice: practice.name, patient: record.patient })
          : t('upload.received.short', { practice: practice.name })}{' '}
        {t('upload.received.receipt')}
      </p>
      {record?.sender && <Lines lines={[{ label: t('upload.sentBy'), value: record.sender }]} />}
      {record && record.files.length > 0 && (
        <section className="grid gap-3">
          <h2 className="text-xl font-bold">{t('upload.received.files')}</h2>
          <ul className="grid gap-2">
            {record.files.map(({ key, name, size }) => (
              <li key={key}>
                <bdi className="font-semibold">{name}</bdi>{' '}
                {record.sentAt === undefined
                  ? sizeOf(size)
                  : t('upload.received.file', { size: sizeOf(size), time: when(record.sentAt) })}
              </li>
            ))}
          </ul>
        </section>
      )}
      {missing.length > 0 && (
        <section className="grid gap-3">
          <h2 className="text-xl font-bold">{t('upload.received.leftOut')}</h2>
          <ul className="grid gap-2">
            {missing.map((file) => (
              <li key={file.key} className="rounded-xl bg-needbg px-4 py-3 text-need">
                <bdi className="font-semibold">{labelOf(t, file)}</bdi> {reasonOf(t, file)}
              </li>
            ))}
          </ul>
          <p>
            {t('upload.received.knows', { practice: practice.name, count: missing.length })}{' '}
            {t('upload.received.found', {
              practice: practice.name,
              phone: practice.phone,
              count: missing.length,
            })}
          </p>
        </section>
      )}
      {invitation && (
        <Invitation
          {...invitation}
          onDone={() => {
            end.current?.focus();
          }}
        />
      )}
      <p ref={end} tabIndex={-1}>
        {t('upload.received.end')}
      </p>
    </Page>
  );
}
