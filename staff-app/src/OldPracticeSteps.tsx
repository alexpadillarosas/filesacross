import { useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type {
  CheckedOldPractice,
  OldPractice,
  OldPracticeForm as Typed,
  WrongEntry,
} from './api/directory';
import { FindOldPractice } from './features/directory/FindOldPractice';
import { OldPracticeForm } from './features/directory/OldPracticeForm';
import { SaveOldPractice } from './features/directory/SaveOldPractice';
import { Page } from './layout/Page';
import { phoneDigits } from './shared/phone';
import type { Status } from './shared/status';

interface Draft {
  /** Made once, so that what is sent again after a lost answer adds nothing twice. */
  form: string;
  typed: Typed;
}

type OpenStep =
  | { what: 'add'; draft: Draft; wrong?: WrongEntry[] }
  | { what: 'save'; draft: Draft; checked: CheckedOldPractice };

/** What was searched for is the beginning of a new entry, as its phone number or its name. */
const draftFrom = (searched: string): Draft => {
  const isPhone = /^\d{3,}$/.test(phoneDigits(searched));
  return {
    form: crypto.randomUUID(),
    typed: {
      name: isPhone ? '' : searched.trim(),
      suburb: '',
      state: '',
      phone: isPhone ? searched.trim() : '',
      listing: '',
      email: '',
    },
  };
};

interface OldPracticeStepsProps {
  practice: string;
  email: string;
  status: Status;
  /** What was searched for before. */
  searched: string;
  onSearched: (typed: string) => void;
  /** Either found, or new in the Directory. */
  onChosen: (entry: OldPractice, isNew: boolean) => void;
  onSessionChanged: () => void;
  /** The way back from the search. */
  children: ReactNode;
}

/** The search in the Directory, and a new entry in two steps. */
export function OldPracticeSteps(props: OldPracticeStepsProps) {
  const { practice, email, status, searched, onSearched, onChosen, onSessionChanged } = props;
  const { t } = useTranslation();
  const [open, setOpen] = useState<OpenStep>();
  const toSearch = () => {
    setOpen(undefined);
  };
  const about = { practice, onSessionChanged };
  if (open?.what === 'add') {
    const { draft, wrong } = open;
    const { form, typed: start } = draft;
    const news = wrong ? { status: t('directory.toCorrect'), statusKind: 'problem' as const } : {};
    return (
      <Page key="add" title={t('directory.addTitle')} {...(status.status ? status : news)}>
        <OldPracticeForm
          {...about}
          start={start}
          startsWrong={wrong}
          onChecked={(typed, checked) => {
            setOpen({ what: 'save', draft: { form, typed }, checked });
          }}
          onBack={toSearch}
        />
      </Page>
    );
  }
  if (open) {
    const { draft, checked } = open;
    return (
      <Page key="save" title={t('directory.reviewTitle')} {...status}>
        <SaveOldPractice
          {...about}
          form={draft.form}
          typedBy={email}
          checked={checked}
          onAdded={(entry) => {
            onChosen(entry, true);
          }}
          onChoose={(entry) => {
            onChosen(entry, false);
          }}
          onCorrect={() => {
            setOpen({ what: 'add', draft });
          }}
          onWrong={(wrong) => {
            setOpen({ what: 'add', draft, wrong });
          }}
          onBack={toSearch}
        />
      </Page>
    );
  }
  return (
    <Page key="search" title={t('directory.title')} {...status}>
      <FindOldPractice
        {...about}
        start={searched}
        onChoose={(entry, typed) => {
          onSearched(typed);
          onChosen(entry, false);
        }}
        onAdd={(typed) => {
          onSearched(typed);
          setOpen({ what: 'add', draft: draftFrom(typed) });
        }}
      />
      {props.children}
    </Page>
  );
}
