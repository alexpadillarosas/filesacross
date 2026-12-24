import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { openSetUp, type OpenedSetUp } from '../../api/setUp';
import { Page } from '../../layout/Page';
import { MainButton } from '../../shared/MainButton';
import { SetUpForm } from './SetUpForm';

type State =
  | { step: 'opening' | 'problem' | 'link-missing' | 'link-refused' | 'maybe-done' }
  | { step: 'opened'; account: OpenedSetUp };

export type Origin = 'command' | 'invitation' | 'reset';

const TEXTS = { command: 'setUp', invitation: 'join', reset: 'setUpAgain' } as const;

interface SetUpPageProps {
  /** Of the private command, an invitation, or a reset. */
  origin: Origin;
  /** From the link. Empty after the page was loaded again. */
  token: string;
  onDone: () => void;
}

export function SetUpPage({ origin, token, onDone }: SetUpPageProps) {
  const { t } = useTranslation();
  const [state, setState] = useState<State>({ step: token ? 'opening' : 'link-missing' });
  // Each opening makes a new key, and only the last one works. React runs effects twice in
  // development, and the page must not show the first of two keys.
  const opened = useRef(false);

  const open = useCallback(async () => {
    try {
      const account = await openSetUp(token);
      setState(account ? { step: 'opened', account } : { step: 'link-refused' });
    } catch {
      setState({ step: 'problem' });
    }
  }, [token]);

  useEffect(() => {
    if (token && !opened.current) {
      opened.current = true;
      void open();
    }
  }, [token, open]);

  const texts = TEXTS[origin];
  const title = t(`${texts}.title`);
  switch (state.step) {
    case 'opening':
      return <Page title={title} step={state.step} status={t('setUp.opening')} />;
    case 'problem':
      return (
        <Page title={title} step={state.step} status={t('status.problem')} statusKind="problem">
          <MainButton
            label={t('setUp.again')}
            onClick={() => {
              setState({ step: 'opening' });
              void open();
            }}
          />
        </Page>
      );
    case 'link-missing':
      return <Page title={title} status={t(`${texts}.linkMissing`)} />;
    case 'link-refused':
      return (
        <Page
          title={title}
          step={state.step}
          status={t(`${texts}.linkRefused`)}
          statusKind="problem"
        >
          {origin !== 'command' && <MainButton label={t('setUp.toSignIn')} onClick={onDone} />}
        </Page>
      );
    case 'maybe-done':
      return (
        <Page title={t('setUp.maybeDone')}>
          <p>{t('setUp.maybeDoneHelp')}</p>
          <MainButton label={t('setUp.toSignIn')} onClick={onDone} />
        </Page>
      );
    case 'opened':
      return (
        <Page title={title} step={state.step}>
          <SetUpForm
            token={token}
            account={state.account}
            onEnd={(step) => {
              // The session has started, and shows what comes next.
              if (step === 'done') {
                onDone();
              } else {
                setState({ step });
              }
            }}
          />
        </Page>
      );
  }
}
