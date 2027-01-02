import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import type { CheckedChange } from './api/addressChanges';
import type { OldPractice } from './api/directory';
import {
  seeOldPractice,
  type CallForm as Typed,
  type CheckedCall,
  type Hidden,
  type OldPracticeOverview,
  type WrongCall,
} from './api/oldPracticeCalls';
import { ChangeOfEntry } from './features/address-changes/ChangeOfEntry';
import { SaveChange } from './features/address-changes/SaveChange';
import { ChosenOldPractice } from './features/directory/ChosenOldPractice';
import { CallForm } from './features/old-practice-calls/CallForm';
import { resultOf } from './features/old-practice-calls/resultOf';
import { SaveCall } from './features/old-practice-calls/SaveCall';
import { WhatIsKnown } from './features/old-practice-calls/WhatIsKnown';
import { Page } from './layout/Page';
import type { PrepareStart } from './Prepare';
import { LINK } from './shared/link';
import { useNewRequestsStopped } from './shared/NoNewRequests';
import { Problem } from './shared/Problem';
import type { Status } from './shared/status';
import { TextButton } from './shared/TextButton';

interface Draft {
  /** Made once, so that what is sent again after a lost answer records nothing twice. */
  form: string;
  typed: Typed;
}

type OpenStep =
  | { what: 'call'; wrong?: WrongCall[]; replaces?: string }
  | { what: 'save'; checked: CheckedCall }
  | { what: 'saveChange'; checked: CheckedChange };

const newDraft = (typed: Typed = { called: false, listing: '', email: '' }): Draft => ({
  form: crypto.randomUUID(),
  typed,
});

interface OldPracticePageProps {
  /** As it was found, until the server says how it is now. */
  entry: OldPractice;
  isNew: boolean;
  practice: string;
  email: string;
  status: Status;
  /** To see another one instead. */
  onOther: (entry: OldPractice) => void;
  onBack: () => void;
  onSessionChanged: () => void;
}

/**
 * One Old Practice, and the call that confirms its email address or gives another one, in two
 * steps.
 */
export function OldPracticePage(props: OldPracticePageProps) {
  const { entry, isNew, practice, email, status, onOther, onBack, onSessionChanged } = props;
  const { t } = useTranslation();
  const isStopped = useNewRequestsStopped();
  const [overview, setOverview] = useState<OldPracticeOverview>();
  const [hidden, setHidden] = useState<Hidden | 'failed'>();
  const [tries, setTries] = useState(0);
  const [open, setOpen] = useState<OpenStep>();
  const [draft, setDraft] = useState(newDraft);
  const [news, setNews] = useState<Status>(
    isNew ? { status: t('directory.added', { name: entry.name }) } : {},
  );
  /** Another one after each thing that somebody did, so that they read on from the beginning. */
  const [step, setStep] = useState(0);
  const { id } = entry;

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await seeOldPractice(practice, id, signal).catch(() => 'failed' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (typeof answer === 'object') {
        setOverview(answer);
      } else if (answer === 'session-changed') {
        setHidden('failed');
        onSessionChanged();
      } else {
        setHidden(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, id, tries, onSessionChanged]);

  const reload = () => {
    setOverview(undefined);
    setHidden(undefined);
    setTries((before) => before + 1);
  };
  const show = (said: Status) => {
    setOpen(undefined);
    setNews(said);
    setStep((before) => before + 1);
  };
  const showNow = (now: OldPracticeOverview) => {
    setOverview(now);
    const result = now.call && resultOf(now.call);
    const how = result === 'WAITING' && now.onlyFilesAcross ? 'WAITING_FOR_FILES_ACROSS' : result;
    show(how ? { status: t(`call.done.${how}`) } : {});
  };
  const showChange = (now: OldPracticeOverview) => {
    setOverview(now);
    show(now.change ? { status: t(`change.done.${now.change.state}`) } : {});
  };
  const outdated = (text: string) => {
    show({ status: text, statusKind: 'problem' });
    reload();
  };
  /** What was typed can be sent again, but only after another call. */
  const used = (text: string) => {
    setDraft(newDraft({ ...draft.typed, called: false }));
    outdated(text);
  };

  if (open?.what === 'call' && overview) {
    const wrong = open.wrong && { status: t('call.toCorrect'), statusKind: 'problem' as const };
    return (
      <Page
        key="call"
        title={t(open.replaces === undefined ? 'call.formTitle' : 'change.formTitle')}
        {...(status.status ? status : wrong)}
      >
        <CallForm
          practice={practice}
          overview={overview}
          replaces={open.replaces}
          start={draft.typed}
          startsWrong={open.wrong}
          onChecked={(typed, checked) => {
            setDraft({ ...draft, typed });
            setOpen(
              'oldEmail' in checked ? { what: 'saveChange', checked } : { what: 'save', checked },
            );
          }}
          onBack={(typed) => {
            setDraft({ ...draft, typed });
            show({});
          }}
          onSessionChanged={onSessionChanged}
        />
      </Page>
    );
  }
  if (open?.what === 'save' && overview) {
    return (
      <Page key="save" title={t('call.reviewTitle')} {...status}>
        <SaveCall
          practice={practice}
          overview={overview}
          form={draft.form}
          typedBy={email}
          checked={open.checked}
          onRecorded={(now) => {
            setDraft(newDraft());
            showNow(now);
          }}
          onCorrect={() => {
            setOpen({ what: 'call' });
          }}
          onWrong={(wrong) => {
            setOpen({ what: 'call', wrong });
          }}
          onUsed={() => {
            used(t('call.refused.form-used'));
          }}
          onSessionChanged={onSessionChanged}
        />
      </Page>
    );
  }
  if (open?.what === 'saveChange' && overview) {
    const replaces = open.checked.oldEmail;
    return (
      <Page key="saveChange" title={t('change.saveTitle')} {...status}>
        <SaveChange
          practice={practice}
          overview={overview}
          form={draft.form}
          typedBy={email}
          checked={open.checked}
          onProposed={(now) => {
            setDraft(newDraft());
            showChange(now);
          }}
          onCorrect={() => {
            setOpen({ what: 'call', replaces });
          }}
          onWrong={(wrong) => {
            setOpen({ what: 'call', wrong, replaces });
          }}
          onUsed={() => {
            used(t('change.refused.form-used'));
          }}
          onOutdated={() => {
            outdated(t('change.refused.address-changed'));
          }}
          onSessionChanged={onSessionChanged}
        />
      </Page>
    );
  }
  const now = overview?.oldPractice ?? entry;
  const start: PrepareStart = { oldPractice: { entry: now, practice, email } };
  return (
    <Page
      key="chosen"
      title={t('directory.entryTitle')}
      step={String(step)}
      {...(status.status ? status : news)}
    >
      <ChosenOldPractice entry={now} />
      <p aria-live="polite" className={overview && 'sr-only'}>
        {!overview && !hidden && t('call.loading')}
      </p>
      <Problem
        text={hidden && t(hidden === 'failed' ? 'call.loadFailed' : `call.seen.${hidden}`)}
      />
      {hidden === 'failed' && <TextButton label={t('call.again')} onClick={reload} />}
      {overview && (
        <WhatIsKnown
          practice={practice}
          email={email}
          overview={overview}
          onStart={() => {
            setOpen({ what: 'call' });
          }}
          onDecided={showNow}
          onOutdated={(why) => {
            outdated(t(`call.refused.${why}`));
          }}
          onStartChange={() => {
            setOpen({ what: 'call', replaces: now.email ?? '' });
          }}
          onOther={onOther}
          onSessionChanged={onSessionChanged}
        >
          {overview.change && (
            <ChangeOfEntry
              practice={practice}
              email={email}
              change={overview.change}
              onlyFilesAcross={overview.onlyFilesAcross}
              onDecided={showChange}
              onOutdated={(why) => {
                outdated(t(`change.refused.${why}`));
              }}
              onSessionChanged={onSessionChanged}
            />
          )}
        </WhatIsKnown>
      )}
      {!isStopped && !now.sameAs && !now.rejected && (
        <Link to="/prepare" state={start} className={LINK}>
          {t('request.toThis')}
        </Link>
      )}
      <TextButton label={t('directory.toSearch')} onClick={onBack} />
    </Page>
  );
}
