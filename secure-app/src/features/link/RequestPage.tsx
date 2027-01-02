import { useEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { SentRequest } from '../../api/sentRequest';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Lines } from '../../shared/Lines';
import { Notice } from '../../shared/Notice';
import { AnswerPages, type Asking } from './AnswerPages';
import { dayOf, weekdayOf } from './day';
import { FormText } from './FormText';
import { PaperForm } from './PaperForm';
import { ReminderPage } from './ReminderPage';
import { Files } from './upload/Files';
import type { LinkStore, LinkView } from './store';
import { dateOf, momentOf } from './time';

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
  const { request, unreachable, answered, reminded } = view;
  /** What this visitor is about to answer. */
  const [asking, setAsking] = useState<Asking | 'reminder'>();
  const isOver =
    typeof request === 'string' ||
    (asking === 'reminder' ? !request.reminder : request.answers.length === 0);
  if (asking && (isOver || answered?.is === 'saved' || reminded?.is === 'saved')) {
    // Once an answer counts, or the page is read again, there is nothing to ask any more.
    setAsking(undefined);
  }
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
  const { reminder } = request;
  if (asking === 'reminder' && reminder) {
    return (
      <ReminderPage
        {...{ reminder, view, store, status }}
        onBack={() => {
          store.askAnother();
          setAsking(undefined);
        }}
      />
    );
  }
  if (asking && asking !== 'reminder') {
    return (
      <AnswerPages
        asking={asking}
        request={request}
        patient={patient.name}
        view={view}
        store={store}
        status={status}
        onAsk={(next) => {
          store.askAnother();
          setAsking(next);
        }}
      />
    );
  }
  const counts = request.answer ? t(`link.answer.kind.${request.answer}`) : '';
  const news =
    answered?.is === 'saved' ||
    answered?.is === 'already' ||
    answered?.is === 'already-same' ||
    answered?.is === 'changed'
      ? t(`link.answer.${answered.is}`, { ...practice, answer: counts })
      : reminded?.is === 'saved' || reminded?.is === 'changed'
        ? t(`link.remind.${reminded.is}`)
        : undefined;
  return (
    <Page
      title={t('link.request.title', { name: patient.name })}
      status={status}
      startsAtNotice={news !== undefined}
    >
      <Notice takesFocus text={news} />
      {request.urgent && (
        <p className="rounded-xl bg-needbg px-4 py-3 font-semibold text-need">
          {t('link.request.urgent')}
        </p>
      )}
      {request.replace && <SendAgain practice={practice.name} replace={request.replace} />}
      {request.asked && <MoreFiles practice={practice.name} asked={request.asked} />}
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
        {request.paper ? (
          <PaperForm request={request} paper={request.paper} view={view} store={store} />
        ) : (
          <Form request={request} view={view} store={store} />
        )}
      </Part>
      <Part title={t('link.request.sending')}>
        {view.uploads ? (
          <Files
            store={view.uploads}
            people={{ practice, patient }}
            isForMore={Boolean(request.asked ?? request.replace)}
            others={{
              answers: request.answers,
              onAnswer: (kind) => {
                store.askAnother();
                setAsking(kind);
              },
            }}
          />
        ) : (
          <p>{t('link.request.phone', practice)}</p>
        )}
        {request.usbRefused && <p>{t('link.request.noUsb')}</p>}
        {request.answer && (
          <>
            <p className="font-semibold">{t('link.answer.chosen', { answer: counts })}</p>
            <p>{t(`link.answer.next.${request.answer}`, practice)}</p>
            <p>{t('link.answer.stillWorks', practice)}</p>
          </>
        )}
        {reminder?.comesOn && (
          <p>{t('link.remind.chosen', { day: weekdayOf(reminder.comesOn) })}</p>
        )}
        {reminder && (
          <TextButton
            label={t(reminder.chosen ? 'link.remind.another' : 'link.remind.start')}
            busy={view.busy}
            onClick={() => {
              store.askAnother();
              setAsking('reminder');
            }}
          />
        )}
        {request.answers.includes('NEEDS_HELP') && (
          <TextButton
            label={t('link.answer.help')}
            busy={view.busy}
            onClick={() => {
              store.askAnother();
              setAsking('NEEDS_HELP');
            }}
          />
        )}
        {request.answers.length > 0 && (
          <TextButton
            label={t('link.answer.cannot')}
            busy={view.busy}
            onClick={() => {
              store.askAnother();
              setAsking('why');
            }}
          />
        )}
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

/** What is still missing. Only ever text, whatever somebody typed, and nothing about what came before. */
function MoreFiles(props: { practice: string; asked: NonNullable<SentRequest['asked']> }) {
  const { practice, asked } = props;
  const { t } = useTranslation();
  return (
    <Part title={t('link.request.moreTitle', { name: practice })}>
      <div className="rounded-xl border border-line px-4 py-3 wrap-anywhere">
        <bdi className="block whitespace-pre-line [unicode-bidi:plaintext]">{asked.message}</bdi>
      </div>
      <p>{t('link.request.moreAsked', { day: dateOf(asked.at) })}</p>
      <p>{t('link.request.moreOnly')}</p>
    </Part>
  );
}

/**
 * Files that the practice can't use. A name is only ever text, and the server leaves it out for everybody but
 * the mailbox that sent the file.
 */
function SendAgain(props: { practice: string; replace: NonNullable<SentRequest['replace']> }) {
  const { files, deletedOn } = props.replace;
  const { t } = useTranslation();
  const facts = { count: files.length, name: props.practice };
  return (
    <Part title={t('link.request.replace.title', facts)}>
      <p>
        {t('link.request.replace.why', facts)}{' '}
        {deletedOn
          ? t('link.request.replace.deletedOn', { ...facts, day: dayOf(deletedOn) })
          : t('link.request.replace.deleted', facts)}
      </p>
      <ul className="list-disc pl-6 wrap-anywhere">
        {files.map((file) => (
          <li key={`${file.day} ${String(file.number)}`}>
            {file.name ? (
              <bdi>{file.name}</bdi>
            ) : (
              t('link.request.replace.file', { number: file.number, day: dayOf(file.day) })
            )}
          </li>
        ))}
      </ul>
      <p>{t('link.request.replace.what')}</p>
      <p>{t('link.request.replace.privacy')}</p>
    </Part>
  );
}

type Patient = NonNullable<SentRequest['patient']>;

/** Who signed, for whom, and with what authority. */
function Signed({ request, patient }: { request: SentRequest; patient: Patient }) {
  const { t } = useTranslation();
  const { signer, helper } = request;
  const { name } = patient;
  if (request.paper) {
    const facts = {
      name,
      date: dayOf(request.paper.signedOn),
      practice: request.practice.name,
    };
    return (
      <Part title={t('link.paper.heading')}>
        <p>
          {signer
            ? t(`link.paper.signedFor.${signer.authority}`, { ...facts, signer: signer.name })
            : helper
              ? t('link.paper.withHelp', { ...facts, helper })
              : t('link.paper.alone', facts)}
        </p>
        {signer?.words && (
          <Lines lines={[{ label: t('link.request.ownWords'), value: signer.words }]} />
        )}
      </Part>
    );
  }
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
      {form.sameAs && (
        <p>{t('link.request.namedAs', { name: form.oldPractice, now: form.sameAs })}</p>
      )}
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
