import { useSyncExternalStore } from 'react';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../../api/sentRequest';
import { Page } from '../../../layout/Page';
import { MainButton, TextButton } from '../../../shared/Buttons';
import { dayOf } from '../day';
import type { LinkStore, LinkView } from '../store';
import { momentOf } from '../time';
import { Files } from './Files';
import { LeftOutFiles, Received, SentFiles } from './Received';
import { arrivedOf, missingIn } from './record';
import type { UploadStore } from './uploads';

interface AddingPageProps {
  practice: SentRequest['practice'];
  view: LinkView;
  store: LinkStore;
  uploads: UploadStore;
}

/** Nobody can answer anything with this link any more. */
const NO_ANSWERS = { answers: [], onAnswer: () => undefined };

/**
 * The link of a record that arrived without one of its files. It is only for adding that. What
 * arrived can be seen here, and never opened or changed.
 */
export function AddingPage({ practice, view, store, uploads }: AddingPageProps) {
  const { t } = useTranslation();
  const { known, files, refused, hasArrived } = useSyncExternalStore(
    uploads.subscribe,
    uploads.now,
  );
  const status = view.unreachable ? t('status.problem') : undefined;
  const close = (
    <TextButton
      label={t(view.busy ? 'link.request.closing' : 'link.request.close')}
      busy={view.busy}
      onClick={store.leave}
    />
  );
  if (known === 'loading') {
    return (
      <Page title={t('link.opening.title')} status={status}>
        <p>{t('link.opening.waiting')}</p>
        {close}
      </Page>
    );
  }
  if (known === 'off') {
    return (
      <Page title={t('upload.adding.off')} status={status}>
        <p>{t('upload.noKinds', practice)}</p>
        {close}
      </Page>
    );
  }
  const adding = typeof known === 'string' ? undefined : known.adding;
  if (!adding) {
    return (
      <Page title={t('link.failed.title')} status={t('status.problem')}>
        <p>{t(known === 'too-busy' ? 'link.failed.too-busy' : 'link.failed.text')}</p>
        <MainButton label={t('link.opening.again')} onClick={uploads.lookAgain} />
        {close}
      </Page>
    );
  }
  const until = adding.untilAt
    ? momentOf(adding.untilAt)
    : t('upload.adding.day', { day: dayOf(adding.until) });
  const record = arrivedOf(adding);
  const missing = missingIn(adding);
  if (hasArrived) {
    return (
      <Received
        practice={practice}
        record={record}
        missing={missing}
        invitation={undefined}
        adding={{ until, onAdd: uploads.addMissing }}
      >
        {close}
      </Received>
    );
  }
  // The server leaves out what the practice doesn't know of the patient. Nothing is asked then.
  const patient = {
    name: adding.patientName ?? t('upload.adding.somebody'),
    dateOfBirth: adding.patientBirthDate ?? undefined,
    previousName: adding.previousName ?? undefined,
  };
  const count = missing.length;
  const isTimeOver = typeof known !== 'string' && known.timeOver;
  const isFull =
    adding.full && typeof known !== 'string' && !known.sent && files.length + refused.length === 0;
  return (
    <Page
      title={
        isTimeOver
          ? t('upload.adding.checking', { count: Math.max(1, files.length) })
          : t('upload.adding.title', { count, patient: patient.name })
      }
      status={status}
    >
      <p>
        {t('upload.adding.text')} {!isTimeOver && t('upload.adding.until', { until })}
      </p>
      <SentFiles record={record} />
      {count > 0 && (
        <section className="grid gap-3">
          <LeftOutFiles missing={missing} />
        </section>
      )}
      <section className="grid gap-3">
        <h2 className="text-xl font-bold">{t('upload.adding.heading', { count })}</h2>
        {isFull ? (
          <p>{t('upload.adding.full', practice)}</p>
        ) : (
          <Files store={uploads} people={{ practice, patient }} others={NO_ANSWERS} />
        )}
      </section>
      {close}
    </Page>
  );
}
