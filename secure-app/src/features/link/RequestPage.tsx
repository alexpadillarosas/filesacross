import { useEffect, useRef, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../api/sentRequest';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Lines } from '../../shared/Lines';
import { Notice } from '../../shared/Notice';
import { dayOf } from './day';
import { FormText } from './FormText';
import type { LinkStore, LinkView } from './store';
import { momentOf } from './time';

interface RequestProps {
  view: LinkView;
  store: LinkStore;
}

/**
 * The Request that is open in this browser. It never says or hints that the Patient asks others,
 * too, and its words are the same for one Old Practice and for several.
 */
export function RequestPage({ view, store }: RequestProps) {
  const { t } = useTranslation();
  const { request, unreachable } = view;
  const status = unreachable ? t('status.problem') : undefined;
  const close = (
    <TextButton
      label={t(view.busy ? 'link.request.closing' : 'link.request.close')}
      busy={view.busy}
      onClick={store.leave}
    />
  );
  if (request === 'loading') {
    return (
      <Page title={t('link.opening.title')} status={status}>
        <p>{t('link.opening.waiting')}</p>
        {close}
      </Page>
    );
  }
  if (request === 'failed' || request === 'too-busy') {
    return (
      <Page title={t('link.failed.title')} status={t('status.problem')}>
        <p>{t(request === 'failed' ? 'link.failed.text' : 'link.failed.too-busy')}</p>
        <MainButton label={t('link.opening.again')} onClick={store.readAgain} />
        {close}
      </Page>
    );
  }
  const { practice, patient } = request;
  if (!patient) {
    return (
      <Page title={t('link.changed.title')} status={status}>
        <p>{t('link.changed.text', { ...practice, reference: request.reference })}</p>
        {close}
      </Page>
    );
  }
  return (
    <Page title={t('link.request.title', { name: patient.name })} status={status}>
      {request.urgent && (
        <p className="rounded-xl bg-needbg px-4 py-3 font-semibold text-need">
          {t('link.request.urgent')}
        </p>
      )}
      <Lines
        lines={[
          { label: t('link.request.born'), value: dayOf(patient.dateOfBirth) },
          ...(patient.previousName
            ? [{ label: t('link.request.previousName'), value: patient.previousName }]
            : []),
          { label: t('link.request.reference'), value: request.reference },
        ]}
      />
      <p>{t('link.request.asks', practice)}</p>
      <p>
        {request.software
          ? t('link.request.formatWith', { name: practice.name, software: request.software })
          : t('link.request.format')}
      </p>
      <p>{t('link.request.fee', { name: practice.name })}</p>
      <Signed request={request} patient={patient} />
      <Part title={t('link.request.contact')}>
        <p>{t('link.request.contactFirst')}</p>
        <Contact of={patient} />
        {request.signer && <Contact of={request.signer} />}
      </Part>
      <Part title={t('link.request.form')}>
        <Form request={request} view={view} store={store} />
      </Part>
      <Part title={t('link.request.sending')}>
        <p>{t('link.request.phone', practice)}</p>
      </Part>
      {close}
    </Page>
  );
}

const Part = ({ title, children }: { title: string; children: ReactNode }) => (
  <section className="grid gap-3">
    <h2 className="text-xl font-bold">{title}</h2>
    {children}
  </section>
);

type Patient = NonNullable<SentRequest['patient']>;

/** Who signed, for whom, and with what authority. */
function Signed({ request, patient }: { request: SentRequest; patient: Patient }) {
  const { t } = useTranslation();
  const { signer, helper } = request;
  const { name } = patient;
  return (
    <Part title={t('link.request.signed')}>
      {signer ? (
        <>
          <p>{t(`link.request.signedFor.${signer.authority}`, { signer: signer.name, name })}</p>
          {signer.words && (
            <Lines lines={[{ label: t('link.request.ownWords'), value: signer.words }]} />
          )}
        </>
      ) : (
        <p>
          {helper
            ? t('link.request.signedWithHelp', { name, helper })
            : t('link.request.signedAlone', { name })}
        </p>
      )}
    </Part>
  );
}

/** One of the two can be missing, and never both. */
function Contact({ of }: { of: { name: string; phone?: string | null; email?: string | null } }) {
  const { t } = useTranslation();
  return (
    <Lines
      lines={[
        { label: t('link.request.name'), value: of.name },
        ...(of.phone ? [{ label: t('link.request.phoneNumber'), value: of.phone }] : []),
        ...(of.email ? [{ label: t('link.request.email'), value: of.email }] : []),
      ]}
    />
  );
}

/** Whoever prints the page wants the form, too. Afterwards, it is as it was. */
function useOpenForPrinting() {
  const details = useRef<HTMLDetailsElement>(null);
  useEffect(() => {
    let wasFolded = false;
    const open = () => {
      if (details.current && !details.current.open) {
        wasFolded = true;
        details.current.open = true;
      }
    };
    const fold = () => {
      if (details.current && wasFolded) {
        details.current.open = false;
      }
      wasFolded = false;
    };
    window.addEventListener('beforeprint', open);
    window.addEventListener('afterprint', fold);
    return () => {
      window.removeEventListener('beforeprint', open);
      window.removeEventListener('afterprint', fold);
    };
  }, []);
  return details;
}

/** Folded, because it is long, and most of it stands above. */
function Form({ request, view, store }: RequestProps & { request: SentRequest }) {
  const { t } = useTranslation();
  const { copy, formAgain } = view;
  const { form } = request;
  const details = useOpenForPrinting();
  if (!form) {
    const isAsking = formAgain === 'coming';
    return (
      <>
        <Notice
          text={t(
            formAgain === undefined || isAsking
              ? 'link.request.notNow'
              : `link.request.again.${formAgain}`,
          )}
        />
        <TextButton
          label={t(isAsking ? 'link.request.again.coming' : 'link.opening.again')}
          busy={isAsking}
          onClick={store.readFormAgain}
        />
      </>
    );
  }
  const isComing = copy?.is === 'coming';
  const problem =
    copy === undefined || isComing || copy.is === 'given'
      ? undefined
      : t(`link.request.copy.${copy.is}`, {
          time: copy.is === 'limit' ? momentOf(copy.nextAt) : undefined,
        });
  return (
    <>
      <details ref={details} className="rounded-xl border border-line px-4 py-3">
        <summary className="cursor-pointer font-semibold text-act">
          {t('link.request.read')}
        </summary>
        <FormText form={form} />
      </details>
      {!form.printable && <p>{t('link.request.boxes')}</p>}
      <MainButton
        label={t(isComing ? 'link.request.copy.coming' : 'link.request.copy.download')}
        busy={isComing}
        onClick={store.download}
      />
      <p aria-live="polite">{copy?.is === 'given' && t('link.request.copy.given')}</p>
      <Notice text={problem} />
    </>
  );
}
