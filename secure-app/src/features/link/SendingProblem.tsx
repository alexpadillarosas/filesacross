import { useTranslation } from 'react-i18next';
import { Notice } from '../../shared/Notice';
import type { LinkProblem } from './store';
import { timeOf } from './time';

/** Why no code was sent, or none works. It says nothing about one that was typed. */
export function SendingProblem({ problem }: { problem: LinkProblem | undefined }) {
  const { t } = useTranslation();
  const words = () => {
    if (problem?.about !== 'sending') {
      return undefined;
    }
    const { why } = problem;
    switch (why.result) {
      case 'limit':
        return t('link.ask.limit', { time: timeOf(why.nextAt) });
      case 'too-busy':
      case 'gone':
        return t(`link.ask.${why.result}`);
      default:
        return t('link.ask.not-sent');
    }
  };
  return <Notice text={words()} />;
}
