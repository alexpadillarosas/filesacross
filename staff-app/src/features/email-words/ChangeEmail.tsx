import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import {
  findEmailWords,
  previewEmail,
  saveEmailWords,
  type EmailText,
  type EmailWording,
  type WrongEmailWords,
} from '../../api/emailWords';
import { Field } from '../../shared/Field';
import { MainButton } from '../../shared/MainButton';
import { News } from '../../shared/News';
import { Problem } from '../../shared/Problem';
import { TextArea } from '../../shared/TextArea';
import { TextButton } from '../../shared/TextButton';
import { EarlierEmails } from './EarlierEmails';
import { Preview } from './Preview';

export interface EmailRowProps {
  /** Of whoever is signed in. */
  email: string;
  now: EmailWording;
  onChanged: (now: EmailWording) => void;
  onSessionChanged: () => void;
}

interface ChangeEmailProps extends EmailRowProps {
  name: string;
  onSaved: (now: EmailWording) => void;
  onClose: () => void;
}

/** The form for other words. Only what somebody has seen as an email can be saved. */
export function ChangeEmail(props: ChangeEmailProps) {
  const { email, now, name, onChanged, onSaved, onClose, onSessionChanged } = props;
  const { t } = useTranslation();
  const [subject, setSubject] = useState(now.subject);
  const [body, setBody] = useState(now.body);
  const [preview, setPreview] = useState<EmailText>();
  const [wrong, setWrong] = useState<WrongEmailWords[]>([]);
  const [problem, setProblem] = useState<string>();
  const [news, setNews] = useState<string>();
  const [busy, setBusy] = useState(false);
  const text = { subject, body };

  const forget = () => {
    setPreview(undefined);
    setWrong([]);
    setProblem(undefined);
    setNews(undefined);
  };
  const fillIn = (next: EmailText) => {
    if (!busy) {
      forget();
      setSubject(next.subject);
      setBody(next.body);
      setNews(t('emailWords.filledIn'));
    }
  };

  async function send() {
    setProblem(undefined);
    setNews(undefined);
    setWrong([]);
    setBusy(true);
    const answer = await (
      preview ? saveEmailWords(now, text, email) : previewEmail(now.template, text)
    ).catch(() => ({ result: 'problem' }) as const);
    switch (answer.result) {
      case 'saved':
        onSaved(answer.now);
        return;
      case 'preview':
        setPreview({ subject: answer.subject, body: answer.body });
        break;
      case 'wrong':
        setPreview(undefined);
        setWrong(answer.wrong);
        break;
      case 'changed':
        await showNewer();
        break;
      case 'session-changed':
        setProblem(t('emailWords.problem'));
        onSessionChanged();
        break;
      default:
        setProblem(t(preview ? 'emailWords.problem' : 'emailWords.previewFailed'));
    }
    setBusy(false);
  }

  /** What was typed stays. */
  async function showNewer() {
    const found = await findEmailWords(AbortSignal.timeout(20_000)).catch(() => undefined);
    const newer =
      typeof found === 'object'
        ? found.find(({ template }) => template === now.template)
        : undefined;
    if (newer) {
      onChanged(newer);
      setProblem(t('emailWords.changed'));
    } else {
      setProblem(t('emailWords.problem'));
      if (found === 'session-changed') {
        onSessionChanged();
      }
    }
  }

  /** Whatever is missing everywhere stands under the text. */
  const problemOf = (part: 'SUBJECT' | 'BODY'): string | undefined =>
    wrong
      .filter((one) => (one.part ?? 'BODY') === part)
      .map((one) => t(`emailWords.wrong.${one.problem}`, { what: one.what ?? '' }))
      .join('\n') || undefined;
  const isOfSubject = problemOf('SUBJECT') !== undefined;

  return (
    <form
      noValidate
      aria-label={name}
      className="grid gap-4"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          void send();
        }
      }}
    >
      <Field
        kind="web"
        label={t('emailWords.subject')}
        autoComplete="off"
        value={subject}
        startsWithFocus
        readOnly={busy}
        problem={problemOf('SUBJECT')}
        onChange={(value) => {
          forget();
          setSubject(value);
        }}
      />
      <TextArea
        label={t('emailWords.body')}
        help={t(now.template === 'REQUEST' ? 'emailWords.bodyHelpBold' : 'emailWords.bodyHelp')}
        rows={16}
        value={body}
        startsWithFocus={false}
        readOnly={busy}
        problem={problemOf('BODY')}
        problemTakesFocus={!isOfSubject}
        onChange={(value) => {
          forget();
          setBody(value);
        }}
      />
      {now.fields.length > 0 && (
        <section className="grid gap-2">
          <h3 className="font-semibold">{t('emailWords.fields')}</h3>
          <p className="text-sm text-soft">{t('emailWords.fieldsHelp')}</p>
          <dl className="grid gap-2">
            {now.fields.map((field) => (
              <div key={field}>
                <dt className="font-mono text-sm">{`{${field}}`}</dt>
                <dd className="text-sm">{t(`emailWords.field.${field}`)}</dd>
              </div>
            ))}
          </dl>
        </section>
      )}
      <section className="grid gap-2">
        <h3 className="font-semibold">{t('emailWords.sentences')}</h3>
        <p className="text-sm text-soft">{t('emailWords.sentencesHelp')}</p>
        <ul className="grid list-disc gap-1 pl-5 text-sm">
          {now.sentences.map((sentence) => (
            <li key={sentence}>{sentence}</li>
          ))}
        </ul>
      </section>
      {preview && <Preview {...preview} hasMark={now.fields.includes('URGENT')} />}
      <News takesFocus text={news} />
      <Problem takesFocus text={problem} />
      <p className="text-sm text-soft">{t('emailWords.counts')}</p>
      <MainButton
        label={t(
          preview
            ? busy
              ? 'emailWords.saving'
              : 'emailWords.save'
            : busy
              ? 'emailWords.checking'
              : 'emailWords.check',
        )}
        busy={busy}
      />
      <TextButton label={t('emailWords.close')} busy={busy} onClick={onClose} />
      {(subject !== now.standardSubject || body !== now.standardBody) && (
        <TextButton
          label={t('emailWords.useStandard')}
          busy={busy}
          onClick={() => {
            fillIn({ subject: now.standardSubject, body: now.standardBody });
          }}
        />
      )}
      <EarlierEmails
        template={now.template}
        standard={{ subject: now.standardSubject, body: now.standardBody }}
        // Another list after somebody else has changed it.
        key={now.version}
        onUse={fillIn}
        onSessionChanged={onSessionChanged}
      />
    </form>
  );
}
