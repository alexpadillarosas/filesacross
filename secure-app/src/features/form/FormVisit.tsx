import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { FormDetails, SigningDevice, TypedSigner } from '../../api/forms';
import { Page } from '../../layout/Page';
import { MainButton } from '../../shared/Buttons';
import { Confirm } from '../../shared/Confirm';
import { Sign } from '../../shared/Sign';
import { Warning } from '../../shared/Warning';
import { DateOfBirth } from './DateOfBirth';
import { ReadForm, type Help } from './ReadForm';
import { SomethingWrong } from './SomethingWrong';
import type { End, Place, Said, Visit, VisitStore } from './visit';
import { WhoSigns } from './WhoSigns';

interface FormVisitProps {
  visit: Visit;
  place: Exclude<Place, { at: 'nowhere' }>;
  store: VisitStore;
}

/** Everything between a scanned code, or the link in an email, and the end of its form. */
export function FormVisit({ visit, place, store }: FormVisitProps) {
  const { t } = useTranslation();
  const status = visit.unreachable ? t('status.problem') : undefined;
  switch (place.at) {
    case 'opening':
      return (
        <Page title={t('open.title')}>
          <p>{t('open.waiting')}</p>
        </Page>
      );
    case 'not-opened':
      return (
        <Page title={t('open.title')} status={t('status.problem')}>
          <MainButton label={t('open.again')} onClick={store.openAgain} />
        </Page>
      );
    case 'end':
      return <Ended why={place.why} device={visit.device} />;
    case 'checking':
    case 'settling':
      return <Covered visit={visit} isSettling={place.at === 'settling'} />;
    case 'date':
    case 'form':
      return (
        <>
          {visit.covered && <Covered visit={visit} />}
          <Kept covered={visit.covered} changes={visit.changes}>
            {place.at === 'date' ? (
              <DateOfBirth visit={visit} status={status} onGive={store.giveDate} />
            ) : (
              <Details
                visit={visit}
                details={place.details}
                said={place.said}
                status={status}
                store={store}
              />
            )}
          </Kept>
          {visit.warning !== undefined && !visit.covered && (
            <Closing
              {...visit.warning}
              isAtHome={visit.device === 'EMAIL'}
              unreachable={visit.unreachable}
              waiting={visit.waiting}
              store={store}
            />
          )}
        </>
      );
  }
}

/** Whoever signs at home has nobody beside them who could show a new code. */
function Ended({ why, device }: { why: End; device: SigningDevice }) {
  const { t } = useTranslation();
  const isAtHome = device === 'EMAIL';
  const title =
    why === 'signed'
      ? t(`end.signed.title.${device}`)
      : isAtHome && why === 'bad-code'
        ? t('atHome.end.bad-code.title')
        : t(`end.${why}.title`);
  const text =
    why === 'returned'
      ? t(`end.returned.text.${device}`)
      : isAtHome
        ? t(`atHome.end.${why}.text`)
        : t(`end.${why}.text`);
  return (
    <Page title={title}>
      <p>{text}</p>
    </Page>
  );
}

interface ClosingProps {
  isAtHome: boolean;
  minutes: number;
  /** Whether nothing can put the end off any more. */
  isLast: boolean;
  /** The server doesn't answer. */
  unreachable: boolean;
  /** It can't be told yet that somebody is there. */
  waiting: boolean;
  store: VisitStore;
}

function Closing({ isAtHome, minutes, isLast, unreachable, waiting, store }: ClosingProps) {
  const { t } = useTranslation();
  return (
    <Warning
      title={t(isLast ? 'warning.lastTitle' : 'warning.title')}
      text={t(!isLast ? 'warning.text' : isAtHome ? 'atHome.warning.last' : 'warning.last', {
        count: minutes,
      })}
      problem={
        isLast
          ? undefined
          : unreachable
            ? t('warning.notSent')
            : waiting
              ? t('warning.waiting')
              : undefined
      }
      button={t(isLast ? 'warning.goOn' : 'warning.stay')}
      onPress={isLast ? store.goOn : store.needMoreTime}
    />
  );
}

/** Until the server has said that the form is still open, or how it was closed. */
function Covered({ visit, isSettling = false }: { visit: Visit; isSettling?: boolean }) {
  const { t } = useTranslation();
  return (
    <Page title={t('check.title')} status={visit.unreachable ? t('status.problem') : undefined}>
      <p>{t(isSettling ? 'check.signed' : 'check.text')}</p>
    </Page>
  );
}

interface KeptProps {
  covered: boolean;
  changes: number;
  children: ReactNode;
}

/** It stays there while it is covered, so that nothing typed is lost, and neither is the place. */
function Kept({ covered, changes, children }: KeptProps) {
  const here = useRef<HTMLDivElement>(null);
  const focused = useRef<HTMLElement>(undefined);
  /** How often it had changed when it was covered. */
  const before = useRef<number>(undefined);
  useLayoutEffect(() => {
    if (covered) {
      before.current ??= changes;
      return;
    }
    if (before.current === undefined) {
      return;
    }
    const news = '[role="alert"][tabindex]:not(:empty)';
    const place =
      (before.current === changes ? undefined : here.current?.querySelector<HTMLElement>(news)) ??
      (here.current?.contains(focused.current ?? null) ? focused.current : undefined) ??
      here.current?.querySelector<HTMLElement>('h1');
    before.current = undefined;
    place?.focus();
  }, [covered, changes]);
  return (
    <div
      ref={here}
      hidden={covered}
      onFocus={(event) => {
        focused.current = event.target;
      }}
    >
      {children}
    </div>
  );
}

interface DetailsProps {
  visit: Visit;
  details: FormDetails;
  said: Said | undefined;
  status: string | undefined;
  store: VisitStore;
}

type Step =
  | {
      at: 'read' | 'confirm' | 'sign';
      changes: number;
      /** Whoever helps was put on the form just before, and nothing was pressed or typed since. */
      hasNewHelp?: boolean;
    }
  /** What somebody had read when they said that something isn't right. */
  | { at: 'wrong'; seen: FormDetails };

const NOBODY: TypedSigner = { name: '', phone: '', email: '' };

/**
 * After the date of birth. When that is asked for again, whoever answers begins at the form. What is
 * typed about whoever helps or signs is kept here until then, and nowhere before the signature.
 */
function Details({ visit, details, said, status, store }: DetailsProps) {
  const { t } = useTranslation();
  const { changes } = visit;
  const { signsFor } = details;
  const [step, setStep] = useState<Step>({ at: 'read', changes });
  // This device can have thought for a moment that the time was over.
  const [help, setHelp] = useState<Help>(() =>
    said && 'helper' in said.who
      ? { ticked: true, name: said.who.helper }
      : { ticked: false, name: '' },
  );
  const [signer, setSigner] = useState(() =>
    said && 'signer' in said.who ? said.who.signer : NOBODY,
  );
  const go = (at: 'read' | 'confirm' | 'sign') => () => {
    store.forgetProblem();
    setStep({ at, changes });
  };
  const sayWrong = () => {
    store.forgetProblem();
    setStep({ at: 'wrong', seen: details });
  };
  if (step.at === 'wrong') {
    return (
      <SomethingWrong
        visit={visit}
        status={status}
        onSend={(problem) => {
          store.giveBack(step.seen, problem);
        }}
        onBack={go('read')}
      />
    );
  }
  const isHelpShown =
    !signsFor &&
    help.ticked &&
    said !== undefined &&
    'helper' in said.who &&
    said.who.helper === help.name;
  // Nobody reads or signs words that don't say who signs, or who helps.
  const words =
    signsFor || isHelpShown ? said : details.says && { says: details.says, who: undefined };
  if (!words) {
    return (
      signsFor && (
        <WhoSigns
          visit={visit}
          signsFor={signsFor}
          typed={signer}
          isNews={step.changes !== changes}
          status={status}
          onType={setSigner}
          onNext={() => {
            setStep({ at: 'read', changes });
            const { words: typedWords, ...others } = signer;
            store.sayWho({
              signer:
                signer.authority === 'OTHER' ? { ...others, words: typedWords ?? '' } : others,
            });
          }}
          onWrong={sayWrong}
        />
      )
    );
  }
  const { says, who } = words;
  // Whatever Staff changed is read again before anybody signs it.
  switch (step.changes === changes ? step.at : 'read') {
    case 'confirm':
      return (
        <Confirm
          says={says}
          isForSomeoneElse={signsFor !== undefined}
          status={status}
          onYes={go('sign')}
          onNo={sayWrong}
          onBack={go('read')}
        />
      );
    case 'sign':
      return (
        <Sign
          says={says}
          busy={visit.busy}
          missing={typeof visit.notSigned === 'object' ? visit.notSigned : []}
          otherName={t(signsFor ? 'sign.wrong.OTHER_SIGNER' : 'sign.wrong.OTHER_NAME')}
          problem={
            typeof visit.notSigned !== 'string'
              ? undefined
              : visit.notSigned === 'too-often'
                ? t(`sign.too-often.${visit.device}`)
                : t(`sign.${visit.notSigned}`)
          }
          status={status}
          onSign={(signature) => {
            store.sign(says, who, signature);
          }}
          onBack={go('read')}
        />
      );
    case 'read':
      return (
        <ReadForm
          visit={visit}
          says={says}
          help={signsFor ? undefined : help}
          isHelpShown={isHelpShown}
          isHelpNew={isHelpShown && step.hasNewHelp === true}
          isNews={step.changes !== changes}
          status={status}
          onHelp={(now) => {
            setHelp(now);
            setStep({ at: 'read', changes: step.changes });
          }}
          onNext={() => {
            if (help.ticked && !isHelpShown && !signsFor) {
              setStep({ at: 'read', changes, hasNewHelp: true });
              store.sayWho({ helper: help.name });
            } else {
              go('confirm')();
            }
          }}
          onOther={store.changeWho}
          onWrong={sayWrong}
        />
      );
  }
}
