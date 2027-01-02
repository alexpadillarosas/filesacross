import { useId, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { OldPractice } from '../../api/directory';
import {
  changeRequests,
  findRequests,
  prepareRequests,
  type Refusal,
  type SigningPack,
  type WrongRequest,
} from '../../api/requests';
import { dayOf } from '../../shared/dates';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { useNewRequestsStopped } from '../../shared/NoNewRequests';
import { openedPage } from '../../shared/openedPage';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { useLimitText } from '../../shared/useLimitText';
import { ChosenOldPractices } from './ChosenOldPractices';
import { ExistingRequests } from './ExistingRequests';
import {
  conflicts,
  formAgain,
  formOf,
  isAboutOthers,
  merge,
  withStaying,
  type Draft,
  type RequestForm,
} from './form';
import { Under18Reminder } from './Under18Reminder';

interface RequestFormProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  /** What is saved, or nothing for a new one. The server is told its version. */
  base: SigningPack | undefined;
  /** The IDs of the Requests that this one takes the place of, if it is a corrected form. */
  corrects: readonly string[];
  /** It is kept outside, so that nothing is lost while somebody looks for an Old Practice. */
  draft: Draft;
  onDraft: (change: (before: Draft) => Draft) => void;
  onAdd: () => void;
  onSaved: (now: SigningPack) => void;
  /** Somebody else saved something, which can also be the signature. */
  onNewer: (now: SigningPack) => void;
  onSessionChanged: () => void;
}

/** Which part of the page each is about, in its order. */
const ABOUT = {
  NAME_MISSING: 'name',
  NAME_TOO_LONG: 'name',
  DATE_OF_BIRTH_MISSING: 'dateOfBirth',
  DATE_OF_BIRTH_WRONG: 'dateOfBirth',
  DATE_OF_BIRTH_IN_FUTURE: 'dateOfBirth',
  PREVIOUS_NAME_TOO_LONG: 'previousName',
  EMAIL_WRONG: 'email',
  PHONE_WRONG: 'phone',
  CONTACT_MISSING: 'email',
  OLD_PRACTICE_MISSING: 'oldPractices',
  OLD_PRACTICE_TWICE: 'oldPractices',
  TOO_MANY_OLD_PRACTICES: 'oldPractices',
  APPOINTMENT_WRONG: 'appointment',
  APPOINTMENT_TOO_FAR: 'appointment',
} as const satisfies Record<WrongRequest, keyof RequestForm>;

type Said = Refusal | 'problem' | { text: string };

/** Whether the check of the Patient ended because of the details, since the page was loaded. */
const hasEnded = ({ patientCheck: now }: SigningPack, before: SigningPack | undefined) =>
  now?.state === 'DETAILS_CHANGED' && now.version > (before?.patientCheck?.version ?? 0);

/** The Patient, the Old Practices and the appointment, until the signature. */
export function RequestForm(props: RequestFormProps) {
  const {
    practice,
    email,
    base,
    corrects,
    draft,
    onDraft,
    onAdd,
    onSaved,
    onNewer,
    onSessionChanged,
  } = props;
  const { t, i18n } = useTranslation();
  const limitText = useLimitText('request.limit');
  const openingLimitText = useLimitText('requests.limit');
  /** A new one isn't there yet, so nobody opened it. */
  const [page] = useState(() => (base ? openedPage(base.id) : ''));
  const { typed, wrong, most, exists } = draft;
  const [said, setSaid] = useState<Said>();
  /** Also whether the check of the Patient ended with it. */
  const [saved, setSaved] = useState<'saved' | 'savedCheckEnded'>();
  const [busy, setBusy] = useState(false);
  /** What FilesAcross decided about a chosen Old Practice meanwhile. */
  const [merged, setMerged] = useState<{ chosen: OldPractice; staying: OldPractice }>();
  const isUsed = exists?.why === 'form-used';
  /** What is typed stays, for when new ones are allowed again. One that is there can be changed. */
  const isOff = useNewRequestsStopped() && !base;
  const whyOff = useId();

  /** Another name or date of birth ends it. */
  const isChecked = base?.patientCheck?.state === 'RECORDED';

  function change(part: Partial<RequestForm>) {
    // What is on its way is what stands on the screen, until the answer comes.
    if (busy) {
      return;
    }
    setSaved(undefined);
    onDraft((before) => {
      const now = { ...before.typed, ...part };
      return {
        ...before,
        typed: now,
        exists:
          before.exists?.why === 'request-exists' && isAboutOthers(before.typed, now)
            ? undefined
            : before.exists,
      };
    });
  }

  async function save() {
    setBusy(true);
    setSaid(undefined);
    setSaved(undefined);
    setMerged(undefined);
    onDraft((before) => ({ ...before, wrong: [] }));
    const { oldPractices, ...details } = typed;
    const sent = {
      typedBy: email,
      details,
      oldPractices: oldPractices.map(({ id }) => id),
      shown: exists?.requests.map(({ id }) => id) ?? [],
    };
    const answer = await (
      base
        ? changeRequests(practice, base, page, sent)
        : prepareRequests(practice, draft.form, sent)
    ).catch(() => undefined);
    switch (answer?.result) {
      case 'session-changed':
        setSaid('problem');
        onSessionChanged();
        break;
      case 'done':
        onDraft((latest) => ({
          ...latest,
          typed: merge(latest.typed, typed, formOf(answer.now)),
          exists: undefined,
        }));
        setSaved(hasEnded(answer.now, base) ? 'savedCheckEnded' : 'saved');
        onSaved(answer.now);
        break;
      case 'wrong':
        onDraft((latest) => ({ ...latest, wrong: answer.wrong, most: answer.most }));
        break;
      case 'request-exists':
      case 'form-used':
        onDraft((latest) => ({
          ...latest,
          exists: { why: answer.result, requests: answer.requests },
        }));
        break;
      case 'entry-merged':
        setMerged(answer);
        setSaid({
          text: t('request.entry.merged', {
            old: answer.chosen.name,
            staying: answer.staying.name,
          }),
        });
        break;
      case 'entry-rejected':
        // Its place on the page says it too.
        onDraft((latest) => ({
          ...latest,
          typed: {
            ...latest.typed,
            oldPractices: latest.typed.oldPractices.map((one) =>
              one.id === answer.chosen.id ? answer.chosen : one,
            ),
          },
        }));
        setSaid({ text: t('request.entry.notAccepted', { old: answer.chosen.name }) });
        break;
      case 'limit':
        setSaid({ text: limitText(answer) });
        break;
      case 'opening-limit':
        setSaid({ text: openingLimitText(answer) });
        break;
      case 'refused':
        if (base && answer.reason.startsWith('pack-')) {
          await showChanges(base);
        } else {
          setSaid(answer.reason);
        }
        break;
      default:
        setSaid('problem');
    }
    setBusy(false);
  }

  /** Somebody else saved first. Nothing that either of them typed is lost. */
  async function showChanges(earlier: SigningPack) {
    const signal = AbortSignal.timeout(20_000);
    const opened = { page, openedBy: email };
    const found = await findRequests(practice, earlier.id, opened, signal).catch(() => undefined);
    if (found?.result !== 'done') {
      setSaid(
        found?.result === 'limit'
          ? { text: openingLimitText(found) }
          : found?.result === 'practice-suspended'
            ? found.result
            : 'problem',
      );
      if (found?.result === 'session-changed') {
        onSessionChanged();
      }
      return;
    }
    const now = found.shown;
    const isWaiting = now.state === 'WAITING_FOR_SIGNATURE';
    const [before, theirs] = [formOf(earlier), isWaiting ? formOf(now) : formAgain(now)];
    const list = new Intl.ListFormat(i18n.language).format(
      conflicts(typed, before, theirs).map((field) =>
        t('settings.theirs', {
          field: t(`request.field.${field}`),
          value:
            field === 'someoneElseSigns'
              ? t(theirs.someoneElseSigns ? 'request.yes' : 'request.no')
              : theirs[field] || t('settings.nothing'),
        }),
      ),
    );
    // Also when it is too late here, for a new one.
    onDraft((latest) => ({
      ...latest,
      typed: merge(latest.typed, before, theirs),
      exists: undefined,
    }));
    if (isWaiting) {
      setSaid({
        text: list
          ? `${t('request.pack-changed')} ${t('settings.sameField', { list })}`
          : t('request.pack-changed'),
      });
    }
    onNewer(now);
  }

  /** The first one on the page that must be corrected takes the focus. */
  const problemOf = (part: keyof RequestForm) => {
    const found = wrong.find((one) => ABOUT[one] === part);
    return {
      problem: found && t(`request.wrong.${found}`, { most }),
      problemTakesFocus: found !== undefined && found === wrong[0],
    };
  };
  const field = (
    name: 'name' | 'dateOfBirth' | 'previousName' | 'email' | 'phone' | 'appointment',
  ) => ({
    label: t(`request.field.${name}`),
    autoComplete: 'off',
    value: typed[name],
    readOnly: busy,
    onChange: (value: string) => {
      change({ [name]: value });
    },
    ...problemOf(name),
  });
  /** Nobody entered these by mistake again. */
  const isCorrection =
    exists?.why === 'request-exists' && exists.requests.every(({ id }) => corrects.includes(id));
  const why = said ?? (busy ? undefined : exists?.why);
  const text =
    typeof why === 'object'
      ? why.text
      : why && t(why === 'request-exists' && isCorrection ? 'correct.exists' : `request.${why}`);
  return (
    <form
      noValidate
      className="grid gap-5"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy && !isUsed && !isOff) {
          void save();
        }
      }}
    >
      <h2 className="font-bold">{t('request.patient')}</h2>
      <Field kind="text" {...field('name')} />
      <Field kind="text" help={t('request.dateHelp')} {...field('dateOfBirth')} />
      <Field kind="text" help={t('request.previousNameHelp')} {...field('previousName')} />
      <p>{t('request.contactHelp')}</p>
      <Field {...field('email')} />
      <Field kind="phone" {...field('phone')} />
      <Tick
        label={t('request.field.someoneElseSigns')}
        help={t('request.someoneElseSignsHelp')}
        checked={typed.someoneElseSigns}
        readOnly={busy}
        onChange={(someoneElseSigns) => {
          change({ someoneElseSigns });
        }}
      />
      <Under18Reminder
        dateOfBirth={dayOf(typed.dateOfBirth)}
        someoneElseSigns={typed.someoneElseSigns}
      />
      <ChosenOldPractices
        chosen={typed.oldPractices}
        requests={base?.requests ?? []}
        busy={busy}
        onAdd={onAdd}
        onRemove={(gone) => {
          change({ oldPractices: typed.oldPractices.filter(({ id }) => id !== gone.id) });
        }}
        {...problemOf('oldPractices')}
      />
      <Field kind="text" help={t('request.appointmentHelp')} {...field('appointment')} />
      <Problem takesFocus text={text} />
      {merged && typed.oldPractices.some(({ id }) => id === merged.chosen.id) && (
        <TextButton
          label={t('directory.use', {
            name: merged.staying.name,
            suburb: merged.staying.suburb,
            state: merged.staying.state,
          })}
          busy={busy}
          onClick={() => {
            const { chosen, staying } = merged;
            change({ oldPractices: withStaying(typed.oldPractices, chosen, staying) });
            setMerged(undefined);
            setSaid({ text: t('request.entry.replaced', { staying: staying.name }) });
          }}
        />
      )}
      {exists && <ExistingRequests requests={exists.requests} corrects={corrects} />}
      {isChecked && !isUsed && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('request.checkEnds')}</p>
      )}
      <News text={saved && t(`request.${saved}`)} />
      {isOff && !isUsed && (
        <p id={whyOff} className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t('request.off')}
        </p>
      )}
      {!isUsed && (
        <MainButton
          label={t(
            busy
              ? 'request.saving'
              : `request.${base ? 'save' : 'prepare'}${exists ? 'Anyway' : ''}`,
          )}
          busy={busy}
          {...(isOff && { offBecause: whyOff })}
        />
      )}
      {isUsed && (
        <TextButton
          label={t('request.another')}
          onClick={() => {
            onDraft((before) => ({ ...before, form: crypto.randomUUID(), exists: undefined }));
          }}
        />
      )}
    </form>
  );
}
