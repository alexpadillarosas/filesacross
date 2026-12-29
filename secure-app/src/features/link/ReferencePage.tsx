import {
  useLayoutEffect,
  useRef,
  useState,
  useSyncExternalStore,
  type ReactNode,
  type SyntheticEvent,
} from 'react';
import { useTranslation } from 'react-i18next';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { TextField } from '../../shared/TextField';
import { CodeForm } from './CodeForm';
import { createReference, type ReferenceProblem, type ReferenceView } from './referenceStore';
import { timeOf } from './time';

interface ReferencePageProps {
  /** With the ID of the link that is open in this browser now. */
  onOpened: (link: string) => void;
  /** What else stands on the first page. */
  children?: ReactNode;
}

/**
 * For an Old Practice that types the Reference instead of using the link. Until the right code, it
 * says the same for every one, and nothing says more than "if it is right" (AD-12).
 */
export function ReferencePage({ onOpened, children }: ReferencePageProps) {
  const { t } = useTranslation();
  const [store] = useState(() => createReference(onOpened));
  const view = useSyncExternalStore(store.subscribe, store.now);
  // Before anything is drawn, because the address can hold a Reference.
  useLayoutEffect(() => store.start(), [store]);
  const { place, busy, problem } = view;
  switch (place.at) {
    case 'no-cookies':
      return (
        <Page title={t('link.noCookies.title')}>
          <p>{t('reference.noCookies')}</p>
          <MainButton label={t('reference.back')} onClick={store.back} />
        </Page>
      );
    case 'asking':
      return (
        <AskPage view={view} onType={store.type} onAsk={store.ask} onHaveCode={store.haveCode}>
          {children}
        </AskPage>
      );
    case 'typing': {
      const { reference, wasAsked, rememberDays = 0 } = place;
      const news = problem?.about === 'code' ? problem : undefined;
      return (
        <Page
          title={t('reference.code.title')}
          status={view.askedAgain ? t('reference.code.askedAgain') : undefined}
        >
          <CodeForm
            rememberDays={rememberDays}
            busy={busy}
            problem={news && codeWords(t, news.why)}
            isRefused={news !== undefined && !['not-sent', 'too-busy'].includes(news.why.result)}
            news={news}
            onEnter={store.enter}
          >
            {t(wasAsked ? 'reference.code.asked' : 'reference.code.notAsked', { reference })}
          </CodeForm>
          <Notice text={problem?.about === 'asking' ? askingWords(t, problem.why) : undefined} />
          <TextButton
            label={t(wasAsked ? 'link.code.another' : 'link.ask.send')}
            busy={busy}
            onClick={store.ask}
          />
          <TextButton label={t('reference.code.change')} busy={busy} onClick={store.back} />
          <p>{t('reference.code.nothing')}</p>
        </Page>
      );
    }
  }
}

interface AskPageProps {
  view: ReferenceView;
  onType: (typed: string) => void;
  onAsk: () => void;
  onHaveCode: () => void;
  children: ReactNode;
}

function AskPage({ view, onType, onAsk, onHaveCode, children }: AskPageProps) {
  const { t } = useTranslation();
  const { typed, busy, problem } = view;
  const form = useRef<HTMLFormElement>(null);
  const isWrong = problem?.why.result === 'not-a-reference';
  // Each problem is a new one, so this happens again after the same mistake.
  useLayoutEffect(() => {
    if (problem?.why.result === 'not-a-reference') {
      form.current?.querySelector('input')?.focus();
    }
  }, [problem]);
  const send = (event: SyntheticEvent) => {
    event.preventDefault();
    onAsk();
  };
  return (
    <Page title={t('reference.title')} hasStatus={false}>
      <p>{t('reference.text')}</p>
      <form ref={form} onSubmit={send} noValidate className="grid gap-5">
        <TextField
          label={t('reference.label')}
          help={t('reference.help')}
          value={typed}
          onChange={onType}
          readOnly={busy}
          problem={isWrong ? t('reference.not-a-reference') : undefined}
        />
        <Notice text={problem && !isWrong ? askingWords(t, problem.why) : undefined} />
        <MainButton label={t(busy ? 'reference.busy' : 'link.ask.send')} busy={busy} />
      </form>
      <TextButton label={t('link.ask.have')} busy={busy} onClick={onHaveCode} />
      {children}
    </Page>
  );
}

type Translate = ReturnType<typeof useTranslation>['t'];

function askingWords(t: Translate, why: ReferenceProblem['why']): string {
  switch (why.result) {
    case 'not-a-reference':
      return t('reference.not-a-reference');
    case 'limit':
      return t('reference.limit', { time: timeOf(why.nextAt) });
    case 'blocked':
      return t('reference.blocked', { time: timeOf(why.nextAt) });
    case 'too-busy':
      return t('link.ask.too-busy');
    default:
      return t('reference.not-sent');
  }
}

function codeWords(t: Translate, why: ReferenceProblem['why']): string {
  switch (why.result) {
    case 'wrong':
      return t('reference.code.wrong', { count: why.triesLeft });
    case 'blocked':
      return t('reference.blocked', { time: timeOf(why.nextAt) });
    case 'not-a-code':
      return t('link.code.not-a-code');
    default:
      return t('link.code.not-sent');
  }
}
