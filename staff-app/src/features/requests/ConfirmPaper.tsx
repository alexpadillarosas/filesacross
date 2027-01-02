import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  confirmScan,
  type Authority,
  type ConfirmResult,
  type WrongPaper,
  type WrongSigner,
} from '../../api/paperForms';
import type { OpenedRequest } from '../../api/requests';
import { Choice } from '../../shared/Choice';
import { longDate } from '../../shared/dates';
import { Field } from '../../shared/Field';
import { isolated } from '../../shared/isolated';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { Tick } from '../../shared/Tick';
import { useLimitText } from '../../shared/useLimitText';
import { unlessSigned } from './unlessSigned';

interface ConfirmPaperProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The ID of the scan that the page shows. */
  file: string;
  /** The button was pressed, so what came of it before is over. */
  onStart: () => void;
  onConfirmed: () => void;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  /** Nobody knows whether it was saved. */
  onUnsure: () => void;
  /** It is signed on a screen, or changed, or ended. */
  onClosed: (why: 'form-signed' | 'request-changed') => void;
  onSessionChanged: () => void;
}

const AUTHORITIES: readonly Authority[] = ['PARENT', 'GUARDIAN', 'ATTORNEY', 'OTHER'];

/** In the order of the page, so that the first one gets the focus. */
const FIELDS = {
  version: ['VERSION_MISSING'],
  signedOn: ['DATE_WRONG', 'DATE_IN_FUTURE', 'DATE_BEFORE_PRINT', 'DATE_TOO_OLD'],
  helper: ['HELPER_MISSING', 'HELPER_TOO_LONG', 'HELPER_LIKE_NUMBER', 'HELPER_OTHER_SIGNS'],
  name: ['NAME_MISSING', 'NAME_TOO_LONG', 'NAME_LIKE_NUMBER', 'NAME_OTHER_SIGNS'],
  phone: ['PHONE_WRONG', 'CONTACT_MISSING'],
  email: ['EMAIL_WRONG'],
  authority: ['AUTHORITY_MISSING'],
  words: ['AUTHORITY_WORDS_MISSING', 'AUTHORITY_WORDS_TOO_LONG', 'AUTHORITY_WORDS_LIKE_NUMBER'],
  readable: ['NOT_READABLE'],
  signed: ['NOT_SIGNED'],
  rightForm: ['NOT_THE_RIGHT_FORM'],
} as const satisfies Record<string, readonly (WrongPaper | WrongSigner)[]>;
type FieldName = keyof typeof FIELDS;

type Outcome =
  | Exclude<
      ConfirmResult,
      { result: 'done' | 'session-changed' | 'form-signed' | 'request-changed' | 'version' }
    >
  | (Extract<ConfirmResult, { result: 'version' }> & { typed: string })
  | { result: 'failed' };

const TICKS = ['readable', 'signed', 'rightForm'] as const;

/**
 * What stands on the paper, as somebody reads it there. Nothing is filled in or ticked beforehand,
 * and what is typed is only in the memory of this page.
 */
export function ConfirmPaper(props: ConfirmPaperProps) {
  const { practice, email, request, file } = props;
  const { onStart, onConfirmed, onChanged, onUnsure, onClosed, onSessionChanged } = props;
  const { t, i18n } = useTranslation();
  const limitText = useLimitText('requests.limit');
  const [version, setVersion] = useState('');
  const [signedOn, setSignedOn] = useState('');
  const [helper, setHelper] = useState('');
  const [signer, setSigner] = useState({ name: '', phone: '', email: '', words: '' });
  const [authority, setAuthority] = useState<Authority | ''>('');
  const [ticked, setTicked] = useState({ readable: false, signed: false, rightForm: false });
  const [busy, setBusy] = useState(false);
  const [outcome, setOutcome] = useState<Outcome>();
  const { someoneElseSigns, frozen } = request;
  const oldPractice = isolated(request.oldPractice.name);
  const name = isolated(request.patient);

  async function save() {
    setBusy(true);
    setOutcome(undefined);
    onStart();
    const number = /^\d{1,6}$/.test(version.trim()) ? Number(version) : undefined;
    const answer = await confirmScan(practice, request.id, email, {
      file,
      signedOn,
      ...ticked,
      ...(number !== undefined && { version: number }),
      ...(someoneElseSigns
        ? {
            signer: {
              name: signer.name,
              ...(signer.phone.trim() && { phone: signer.phone }),
              ...(signer.email.trim() && { email: signer.email }),
              ...(authority && { authority }),
              ...(authority === 'OTHER' && { words: signer.words }),
            },
          }
        : helper.trim() && { helper }),
    }).catch(() => ({ result: 'failed' }) as const);
    setBusy(false);
    switch (answer.result) {
      case 'done':
        onConfirmed();
        break;
      case 'session-changed':
        setOutcome({ result: 'failed' });
        onSessionChanged();
        break;
      case 'form-signed':
      case 'request-changed':
        onClosed(answer.result);
        break;
      case 'version':
        setOutcome({ ...answer, typed: version.trim() });
        break;
      default:
        setOutcome(answer);
        if (answer.result === 'files-changed') {
          onChanged();
        } else if (answer.result === 'failed') {
          onUnsure();
        }
    }
  }

  const wrong: readonly (WrongPaper | WrongSigner)[] =
    outcome?.result === 'wrong' ? [...outcome.paper, ...outcome.signer] : [];
  const reasonOf = (field: FieldName) =>
    (FIELDS[field] as readonly (WrongPaper | WrongSigner)[]).find((one) => wrong.includes(one));
  const first = (Object.keys(FIELDS) as FieldName[]).find((field) => reasonOf(field));
  const problemOf = (field: FieldName) => {
    const reason = reasonOf(field);
    return {
      problem: reason && t(`paper.wrong.${reason as WrongPaper}`, { practice: oldPractice }),
      problemTakesFocus: field === first,
      readOnly: busy,
    };
  };
  const problem = !outcome
    ? undefined
    : outcome.result === 'wrong'
      ? wrong.includes('NOT_LOOKED_AT')
        ? t('paper.wrong.NOT_LOOKED_AT')
        : first
          ? undefined
          : t('paper.notSaved.unclear')
      : outcome.result === 'version'
        ? t(`paper.notSaved.version.${outcome.why ?? 'DETAILS_CHANGED'}`, {
            typed: outcome.typed,
            version: outcome.newest,
            name,
          })
        : outcome.result === 'limit'
          ? limitText(outcome)
          : t(`paper.notSaved.${unlessSigned(outcome.result, frozen)}`);
  const typeSigner = (part: Partial<typeof signer>) => {
    setSigner((before) => ({ ...before, ...part }));
  };
  const text = { kind: 'text', autoComplete: 'off' } as const;
  return (
    <form
      noValidate
      className="grid w-full gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void save();
        }
      }}
    >
      <h3 className="font-bold">{t('paper.compareHeading')}</h3>
      <p className="wrap-anywhere">
        {t('paper.compare', {
          reference: request.reference,
          practice: oldPractice,
          name,
          date: longDate(request.dateOfBirth, i18n.language),
        })}
      </p>
      <Field
        {...text}
        kind="number"
        label={t('paper.version')}
        help={t('paper.versionHelp')}
        value={version}
        onChange={setVersion}
        {...problemOf('version')}
      />
      <Field
        {...text}
        label={t('paper.signedOn')}
        help={t('paper.signedOnHelp')}
        value={signedOn}
        onChange={setSignedOn}
        {...problemOf('signedOn')}
      />
      {someoneElseSigns ? (
        <>
          <Field
            {...text}
            label={t('signer.name')}
            value={signer.name}
            onChange={(value) => {
              typeSigner({ name: value });
            }}
            {...problemOf('name')}
          />
          <Field
            {...text}
            kind="phone"
            label={t('request.field.phone')}
            help={t('paper.contactHelp')}
            value={signer.phone}
            onChange={(value) => {
              typeSigner({ phone: value });
            }}
            {...problemOf('phone')}
          />
          <Field
            autoComplete="off"
            label={t('request.field.email')}
            value={signer.email}
            onChange={(value) => {
              typeSigner({ email: value });
            }}
            {...problemOf('email')}
          />
          <Choice
            label={t('signer.as')}
            value={authority}
            none={t('paper.pick')}
            options={AUTHORITIES.map((value) => ({ value, label: t(`signer.authority.${value}`) }))}
            onChange={setAuthority}
            {...problemOf('authority')}
          />
          {authority === 'OTHER' && (
            <Field
              {...text}
              label={t('paper.words')}
              value={signer.words}
              onChange={(value) => {
                typeSigner({ words: value });
              }}
              {...problemOf('words')}
            />
          )}
          <p className="text-soft">
            {t(frozen ? 'paper.patientSignedClosed' : 'paper.patientSigned', { name })}
          </p>
        </>
      ) : (
        <>
          <Field
            {...text}
            label={t('paper.helper')}
            value={helper}
            onChange={setHelper}
            {...problemOf('helper')}
          />
          <p className="text-soft">
            {t(frozen ? 'paper.otherSignedClosed' : 'paper.otherSigned', { name })}
          </p>
        </>
      )}
      {TICKS.map((tick) => (
        <Tick
          key={tick}
          label={t(`paper.tick.${tick}`, { practice: oldPractice })}
          checked={ticked[tick]}
          onChange={(isTicked) => {
            setTicked((before) => ({ ...before, [tick]: isTicked }));
          }}
          {...problemOf(tick)}
        />
      ))}
      <Problem takesFocus text={problem} />
      <div className="grid gap-2">
        <MainButton label={t(busy ? 'paper.saving' : 'paper.confirm')} busy={busy} />
        <p className="text-soft">{t('paper.final')}</p>
      </div>
    </form>
  );
}
