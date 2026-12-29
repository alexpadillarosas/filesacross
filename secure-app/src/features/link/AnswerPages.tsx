import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { AnswerKind } from '../../api/answers';
import type { SentRequest } from '../../api/sentRequest';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { TextArea } from '../../shared/TextArea';
import type { LinkStore, LinkView } from './store';

/** Which question is asked: about one answer, or first which one it is. */
export type Asking = AnswerKind | 'why';

interface AnswerPagesProps {
  asking: Asking;
  request: SentRequest;
  patient: string;
  view: LinkView;
  store: LinkStore;
  status: string | undefined;
  /** Another question, or back to the Request. */
  onAsk: (next: Asking | undefined) => void;
}

/** What the visitor says instead of sending the Record. Nothing leaves before the last button. */
export function AnswerPages(props: AnswerPagesProps) {
  const { asking, request, status, onAsk } = props;
  const { t } = useTranslation();
  if (asking !== 'why') {
    // Another answer begins with no words and is another press.
    return <Question key={asking} {...props} kind={asking} />;
  }
  return (
    <Page title={t('link.answer.whyTitle')} status={status}>
      <p>{t('link.answer.why', request.practice)}</p>
      {request.answers
        .filter((kind) => kind !== 'NEEDS_HELP')
        .map((kind) => (
          <TextButton
            key={kind}
            label={t(`link.answer.kind.${kind}`)}
            onClick={() => {
              onAsk(kind);
            }}
          />
        ))}
      <TextButton
        label={t('link.answer.back')}
        onClick={() => {
          onAsk(undefined);
        }}
      />
    </Page>
  );
}

/** It says what stops before anything does. */
function Question(props: AnswerPagesProps & { kind: AnswerKind }) {
  const { kind, request, patient, view, store, status, onAsk } = props;
  const { t } = useTranslation();
  const [reason, setReason] = useState('');
  const [press] = useState(() => crypto.randomUUID());
  /** Nobody knows whether it arrived. Then other words could be lost, so they stay as they were. */
  const [isUnsure, setIsUnsure] = useState(false);
  const { practice } = request;
  const { busy, answered } = view;
  const is = answered?.is;
  if (is === 'not-sent' && !isUnsure) {
    setIsUnsure(true);
  }
  if (is === 'too-long' && isUnsure) {
    // So these words never arrived before either, and nothing is lost by changing them.
    setIsUnsure(false);
  }
  const problem =
    is === 'too-long' || is === 'not-sent' || is === 'too-busy'
      ? t(`link.answer.${is}`)
      : undefined;
  const isTooLong = is === 'too-long';
  return (
    <Page title={t(`link.answer.question.${kind}.title`, { ...practice, patient })} status={status}>
      <form
        noValidate
        className="grid gap-5"
        onSubmit={(event) => {
          event.preventDefault();
          if (!busy) {
            store.answer({ kind, reason, press });
          }
        }}
      >
        <p>{t(`link.answer.question.${kind}.text`)}</p>
        <TextArea
          label={t('link.answer.reason')}
          help={t('link.answer.reasonHelp', practice)}
          value={reason}
          readOnly={busy || isUnsure}
          onChange={setReason}
          problem={isTooLong ? problem : undefined}
        />
        <Notice text={isTooLong ? undefined : problem} />
        <MainButton
          label={t(busy ? 'link.answer.busy' : `link.answer.question.${kind}.confirm`)}
          busy={busy}
        />
      </form>
      <TextButton
        label={t('link.answer.back')}
        busy={busy}
        onClick={() => {
          onAsk(kind === 'NEEDS_HELP' ? undefined : 'why');
        }}
      />
    </Page>
  );
}
