import { useTranslation } from 'react-i18next';
import type { ShownLink } from '../../api/links';
import { Page } from '../../layout/Page';
import { TextButton } from '../../shared/Buttons';
import { CodeForm } from '../../shared/CodeForm';
import { SendingProblem } from './SendingProblem';
import type { LinkStore, LinkView } from './store';
import { timeOf } from './time';

interface EnterCodeProps {
  practice: NonNullable<ShownLink['practice']>;
  /** 0 when no browser is remembered. */
  rememberDays: number;
  view: LinkView;
  store: LinkStore;
}

export function EnterCode({ practice, rememberDays, view, store }: EnterCodeProps) {
  const { t } = useTranslation();
  const { busy, problem } = view;
  const news = problem?.about === 'code' ? problem : undefined;
  const words = () => {
    if (!news) {
      return undefined;
    }
    const { why } = news;
    switch (why.result) {
      case 'wrong':
        return t('link.code.wrong', { count: why.triesLeft });
      case 'blocked':
        return t('link.code.blocked', { time: timeOf(why.nextAt) });
      case 'not-a-code':
      case 'too-old':
        return t(`link.code.${why.result}`);
      default:
        return t('link.code.not-sent');
    }
  };
  return (
    <Page title={t('link.code.title')} status={view.sent && t(`link.code.${view.sent}`)}>
      <CodeForm
        rememberDays={rememberDays}
        busy={busy}
        problem={words()}
        isRefused={news !== undefined && !['not-sent', 'too-busy'].includes(news.why.result)}
        news={news}
        onEnter={store.enter}
      >
        {t('link.code.text')}
      </CodeForm>
      <SendingProblem problem={problem} />
      <TextButton label={t('link.code.another')} busy={busy} onClick={store.askForCode} />
      <p>{t('link.code.nothing', practice)}</p>
    </Page>
  );
}
