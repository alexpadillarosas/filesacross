import { useRef, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { Released } from '../../../api/releases';
import type { SentRequest } from '../../../api/sentRequest';
import { Page } from '../../../layout/Page';
import { MainButton } from '../../../shared/Buttons';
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
  /** How a link for missing files ended, and left out for every other one. */
  ending?: Released['ending'];
  /** How many files came the last time. */
  added?: number;
  /** The link goes on until then, only for what is missing. */
  adding?: { until: string; onAdd: () => void };
  /** Under everything else. */
  children?: ReactNode;
}

/** The practice has the files. This is the last page, unless the link goes on for a missing one. */
export function Received(props: ReceivedProps) {
  const { practice, record, missing, invitation, ending, added = 1, adding, children } = props;
  const { t } = useTranslation();
  const end = useRef<HTMLParagraphElement>(null);
  /** Something that was missing came, and nothing was left out again. */
  const isAddition = ending === 'COMPLETE' || ending === 'ADDED';
  return (
    <Page
      title={
        isAddition ? t('upload.adding.doneTitle', { count: added }) : t('upload.received.title')
      }
    >
      <p>
        {ending === 'COMPLETE'
          ? t('upload.adding.done', { practice: practice.name })
          : ending === 'ADDED'
            ? t('upload.adding.added', { practice: practice.name, phone: practice.phone })
            : record?.patient
              ? t('upload.received.text', { practice: practice.name, patient: record.patient })
              : t('upload.received.short', { practice: practice.name })}{' '}
        {t('upload.received.receipt')}
      </p>
      {record?.sender && <Lines lines={[{ label: t('upload.sentBy'), value: record.sender }]} />}
      {record && <SentFiles record={record} />}
      {missing.length > 0 && (
        <section className="grid gap-3">
          <LeftOutFiles missing={missing} />
          <p>
            {t('upload.received.knows', { practice: practice.name, count: missing.length })}{' '}
            {!adding &&
              t('upload.received.found', {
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
      {adding && (
        <>
          <MainButton
            label={t('upload.adding.start', { count: missing.length })}
            onClick={adding.onAdd}
          />
          <p>{t('upload.adding.later', { until: adding.until })}</p>
        </>
      )}
      <p ref={end} tabIndex={-1}>
        {t('upload.received.end')}
      </p>
      {children}
    </Page>
  );
}

/** Only to read. Nothing in it can be pressed. */
export function SentFiles({ record }: { record: SentRecord }) {
  const { t } = useTranslation();
  const { files, sentAt } = record;
  return (
    files.length > 0 && (
      <section className="grid gap-3">
        <h2 className="text-xl font-bold">{t('upload.received.files')}</h2>
        <ul className="grid gap-2">
          {files.map(({ key, name, size, at = sentAt }) => (
            <li key={key}>
              <bdi className="font-semibold">{name}</bdi>{' '}
              {at === undefined
                ? sizeOf(size)
                : t('upload.received.file', { size: sizeOf(size), time: when(at) })}
            </li>
          ))}
        </ul>
      </section>
    )
  );
}

/** As above, each with its reason. */
export function LeftOutFiles({ missing }: { missing: Missing[] }) {
  const { t } = useTranslation();
  return (
    <>
      <h2 className="text-xl font-bold">{t('upload.received.leftOut')}</h2>
      <ul className="grid gap-2">
        {missing.map((file) => (
          <li key={file.key} className="rounded-xl bg-needbg px-4 py-3 text-need">
            <bdi className="font-semibold">{labelOf(t, file)}</bdi> {reasonOf(t, file)}
          </li>
        ))}
      </ul>
    </>
  );
}
