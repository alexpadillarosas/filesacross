import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { checkChange, type ChangeRefusal, type CheckedChange } from '../../api/addressChanges';
import {
  checkCall,
  type CallForm as Typed,
  type CallRefusal,
  type CheckedCall,
  type OldPracticeOverview,
  type WrongCall,
} from '../../api/oldPracticeCalls';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { ListingLink } from '../../shared/ListingLink';

interface CallFormProps {
  practice: string;
  overview: OldPracticeOverview;
  /** The address that is confirmed now, when the new one is to take its place. */
  replaces?: string | undefined;
  start: Typed;
  /** What the server refused when it was saved. */
  startsWrong?: WrongCall[] | undefined;
  /** Nothing is missing, and nothing is saved yet. */
  onChecked: (typed: Typed, checked: CheckedCall | CheckedChange) => void;
  /** With what was typed, so that it can be kept. */
  onBack: (typed: Typed) => void;
  onSessionChanged: () => void;
}

/** What somebody did and was told in a call to an Old Practice. The server checks every field. */
export function CallForm(props: CallFormProps) {
  const { practice, overview, replaces, start, startsWrong = [] } = props;
  const { onChecked, onBack, onSessionChanged } = props;
  const { t } = useTranslation();
  const [typed, setTyped] = useState(start);
  const [wrong, setWrong] = useState(startsWrong);
  const [reason, setReason] = useState<string>();
  const [busy, setBusy] = useState(false);
  const { id, listing } = overview.oldPractice;
  const phone = groupPhone(overview.oldPractice.phone);
  const change = (part: Partial<Typed>) => {
    setTyped((before) => ({ ...before, ...part }));
  };

  const textOf = (why: CallRefusal | ChangeRefusal | 'checkFailed') =>
    replaces !== undefined
      ? t(`change.refused.${why as ChangeRefusal | 'checkFailed'}`)
      : t(`call.refused.${why as CallRefusal | 'checkFailed'}`);

  async function send() {
    setBusy(true);
    setReason(undefined);
    setWrong([]);
    const check = replaces === undefined ? checkCall : checkChange;
    const result = await check(practice, id, typed).catch(() => 'checkFailed' as const);
    if (typeof result === 'object' && 'email' in result) {
      onChecked(typed, result);
      return;
    }
    setBusy(false);
    if (typeof result === 'object') {
      setWrong(result.wrong);
    } else if (result === 'session-changed') {
      setReason(t('call.refused.checkFailed'));
      onSessionChanged();
    } else {
      setReason(textOf(result));
    }
  }

  // Of all the wrong ones, the first on the page takes the focus.
  const problemOf = (one: WrongCall) => {
    const isWrong = wrong.includes(one);
    return {
      problem: isWrong ? t(`call.wrong.${one}`) : undefined,
      problemTakesFocus: isWrong && one === wrong[0],
    };
  };
  return (
    <form
      noValidate
      className="grid gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void send();
        }
      }}
    >
      <p className="font-semibold wrap-anywhere">{overview.oldPractice.name}</p>
      <p>{t('call.callHelp', { phone })}</p>
      {replaces !== undefined ? (
        <p>{t(replaces ? 'change.formHelp' : 'change.formHelpStopped', { address: replaces })}</p>
      ) : overview.onlyFilesAcross ? (
        <p>{t('call.onlyFilesAcross')}</p>
      ) : (
        overview.needsSecond && <p>{t('call.needsSecond')}</p>
      )}
      {replaces === undefined && overview.typedEmail && (
        <p className="wrap-anywhere">{t('call.typedEmail', { address: overview.typedEmail })}</p>
      )}
      <Tick
        label={t('call.called', { phone })}
        checked={typed.called}
        readOnly={busy}
        onChange={(called) => {
          change({ called });
        }}
        {...problemOf('CALL_MISSING')}
      />
      <ListingLink address={listing} text="call.openEntryListing" />
      <Field
        kind="web"
        label={t('call.listing')}
        help={t('call.listingHelp')}
        autoComplete="off"
        value={typed.listing}
        readOnly={busy}
        onChange={(value) => {
          change({ listing: value });
        }}
        {...problemOf('LISTING_WRONG')}
      />
      <Field
        label={t('call.emailGiven')}
        help={t('call.emailGivenHelp')}
        autoComplete="off"
        value={typed.email}
        readOnly={busy}
        onChange={(email) => {
          change({ email });
        }}
        {...problemOf('EMAIL_WRONG')}
      />
      <Problem takesFocus text={reason} />
      <MainButton label={t(busy ? 'call.checking' : 'call.check')} busy={busy} />
      <TextButton
        label={t('call.back')}
        busy={busy}
        onClick={() => {
          onBack(typed);
        }}
      />
    </form>
  );
}
