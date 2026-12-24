import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { openSetUp, type OpenedSetUp } from '../../api/setUp';
import { Page } from '../../layout/Page';
import { MainButton } from '../../shared/MainButton';
import { SetUpForm } from './SetUpForm';

type State =
  | { step: 'opening' | 'problem' | 'link-missing' | 'link-refused' | 'maybe-done' | 'done' }
  | { step: 'opened'; account: OpenedSetUp };

interface SetUpPageProps {
  /** From the link of the private command. Empty after the page was loaded again. */
  token: string;
  onDone: () => void;
}

export function SetUpPage({ token, onDone }: SetUpPageProps) {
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

  switch (state.step) {
    case 'opening':
      return <Page title={t('setUp.title')} step={state.step} status={t('setUp.opening')} />;
    case 'problem':
      return (
        <Page
          title={t('setUp.title')}
          step={state.step}
          status={t('status.problem')}
          statusKind="problem"
        >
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
      return <Page title={t('setUp.title')} status={t('setUp.linkMissing')} />;
    case 'link-refused':
      return (
        <Page
          title={t('setUp.title')}
          step={state.step}
          status={t('setUp.linkRefused')}
          statusKind="problem"
        />
      );
    case 'maybe-done':
      return (
        <Page title={t('setUp.maybeDone')}>
          <p>{t('setUp.maybeDoneHelp')}</p>
          <MainButton label={t('setUp.toSignIn')} onClick={onDone} />
        </Page>
      );
    case 'done':
      return (
        <Page title={t('setUp.done')}>
          <p>{t('setUp.doneHelp')}</p>
          <MainButton label={t('setUp.toSignIn')} onClick={onDone} />
        </Page>
      );
    case 'opened':
      return (
        <Page title={t('setUp.title')} step={state.step}>
          <SetUpForm
            token={token}
            account={state.account}
            onEnd={(step) => {
              setState({ step });
            }}
          />
        </Page>
      );
  }
}
