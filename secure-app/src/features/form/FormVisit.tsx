import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { SignerForm } from '../../api/forms';
import { Page } from '../../layout/Page';
import { MainButton } from '../../shared/Buttons';
import { DateOfBirth } from './DateOfBirth';
import { ReadForm } from './ReadForm';
import { SomethingWrong } from './SomethingWrong';
import type { Place, Visit, VisitStore } from './visit';
import { Warning } from './Warning';

interface FormVisitProps {
  visit: Visit;
  place: Exclude<Place, { at: 'nowhere' }>;
  store: VisitStore;
}

/** Everything between a scanned code and the end of its form. */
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
      return (
        <Page title={t(`end.${place.why}.title`)}>
          <p>{t(`end.${place.why}.text`)}</p>
        </Page>
      );
    case 'checking':
      return <Covered visit={visit} />;
    case 'date':
    case 'form':
      return (
        <>
          {visit.covered && <Covered visit={visit} />}
          <Kept covered={visit.covered} changes={visit.changes}>
            {place.at === 'date' ? (
              <DateOfBirth visit={visit} status={status} onGive={store.giveDate} />
            ) : (
              <Details visit={visit} says={place.says} status={status} store={store} />
            )}
          </Kept>
          {visit.warning !== undefined && !visit.covered && (
            <Warning
              {...visit.warning}
              unreachable={visit.unreachable}
              onStay={store.needMoreTime}
              onGoOn={store.goOn}
            />
          )}
        </>
      );
  }
}

/** Until the server has said that the form is still open. */
function Covered({ visit }: { visit: Visit }) {
  const { t } = useTranslation();
  return (
    <Page title={t('check.title')} status={visit.unreachable ? t('status.problem') : undefined}>
      <p>{t('check.text')}</p>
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
  says: SignerForm;
  status: string | undefined;
  store: VisitStore;
}

/** After the date of birth. When that is asked for again, whoever answers begins at the form. */
function Details({ visit, says, status, store }: DetailsProps) {
  /** What somebody had read when they said that something isn't right. */
  const [wrong, setWrong] = useState<SignerForm>();
  return wrong ? (
    <SomethingWrong
      visit={visit}
      status={status}
      onSend={(problem) => {
        store.giveBack(wrong, problem);
      }}
      onBack={() => {
        store.forgetProblem();
        setWrong(undefined);
      }}
    />
  ) : (
    <ReadForm
      says={says}
      changes={visit.changes}
      status={status}
      onWrong={() => {
        setWrong(says);
      }}
    />
  );
}
