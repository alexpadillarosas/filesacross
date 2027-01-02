import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { openSetUp, type OpenedSetUp } from '../../api/setUp';
import { Page } from '../../layout/Page';
import { MainButton } from '../../shared/MainButton';
import { PasskeySetUp } from './PasskeySetUp';
import { SetUpForm } from './SetUpForm';

type State =
  | {
      step:
        | 'opening'
        | 'problem'
        | 'link-missing'
        | 'link-refused'
        | 'maybe-done'
        | 'passkeys-again'
        | 'passkeys-maybe-done';
    }
  | { step: 'opened'; account: OpenedSetUp }
  | { step: 'passkeys'; email: string };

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
  const [passkeyStep, setPasskeyStep] = useState('start');
  // Each opening makes a new key, and only the last one works. React runs effects twice in
  // development, and the page must not show the first of two keys.
  const opened = useRef(false);

  const open = useCallback(async () => {
    try {
      const account = await openSetUp(token);
      if (!account) {
        setState({ step: 'link-refused' });
        return;
      }
      if (account.key) {
        setState({ step: 'opened', account });
        return;
      }
      setPasskeyStep('start');
      // Nobody else has passkeys.
      setState(
        origin === 'command' ? { step: 'passkeys', email: account.email } : { step: 'problem' },
      );
    } catch {
      setState({ step: 'problem' });
    }
  }, [token, origin]);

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
    case 'passkeys-again':
      return (
        <Page
          title={title}
          step={state.step}
          status={t('passkeys.startAgain')}
          statusKind="problem"
        >
          <MainButton
            label={t('passkeys.again')}
            onClick={() => {
              setState({ step: 'opening' });
              void open();
            }}
          />
        </Page>
      );
    case 'maybe-done':
    case 'passkeys-maybe-done':
      return (
        <Page title={t('setUp.maybeDone')}>
          <p>{t(state.step === 'maybe-done' ? 'setUp.maybeDoneHelp' : 'passkeys.maybeDoneHelp')}</p>
          <MainButton label={t('setUp.toSignIn')} onClick={onDone} />
        </Page>
      );
    case 'passkeys':
      return (
        <Page title={title} step={`passkeys ${passkeyStep}`}>
          <PasskeySetUp
            email={state.email}
            onStep={setPasskeyStep}
            onEnd={(result) => {
              if (result === 'done') {
                onDone();
              } else {
                setState({ step: result === 'link-refused' ? result : `passkeys-${result}` });
              }
            }}
          />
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
