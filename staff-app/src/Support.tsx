import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, useLocation, useParams } from 'react-router';
import { openForSupport, type SupportOpened } from './api/support';
import { OpenedForSupport } from './features/support/OpenedForSupport';
import { SupportLog } from './features/support/SupportLog';
import { ProblemsLink, SupportProblemList } from './features/support/SupportProblemList';
import { NOTHING_SEARCHED, SupportSearch } from './features/support/SupportSearch';
import { Page } from './layout/Page';
import { LINK } from './shared/link';
import { MainButton } from './shared/MainButton';
import { Problem } from './shared/Problem';
import { TextButton } from './shared/TextButton';
import type { Status } from './shared/status';

export type SupportScreen = 'support' | 'support-problems' | 'support-request' | 'support-log';

interface SupportProps {
  status: Status;
  onSessionChanged: () => void;
}

/** Where the Super Admin finds out why a Request is stuck. What was searched stays between them. */
export function Support({ screen, ...props }: SupportProps & { screen: SupportScreen }) {
  const { status, onSessionChanged } = props;
  const { t } = useTranslation();
  const { request = '' } = useParams();
  const [searched, setSearched] = useState(NOTHING_SEARCHED);
  switch (screen) {
    case 'support':
      return (
        <Page key={screen} title={t('support.title')} {...status}>
          <p>{t('support.lead')}</p>
          <ProblemsLink onSessionChanged={onSessionChanged} />
          <Link to="/support/log" className={LINK}>
            {t('support.logTitle')}
          </Link>
          <SupportSearch
            searched={searched}
            onSearched={setSearched}
            onSessionChanged={onSessionChanged}
          />
          <Link to="/" className={LINK}>
            {t('security.toHome')}
          </Link>
        </Page>
      );
    case 'support-problems':
      return (
        <Page key={screen} title={t('support.problemsTitle')} {...status}>
          <SupportProblemList onSessionChanged={onSessionChanged} />
          <ToSupport />
        </Page>
      );
    case 'support-log':
      return (
        <Page key={screen} title={t('support.logTitle')} {...status}>
          <SupportLog onSessionChanged={onSessionChanged} />
          <ToSupport />
        </Page>
      );
    case 'support-request':
      // Nothing of one Request stays on the page of another.
      return <OneForSupport key={request} request={request} {...props} />;
  }
}

function ToSupport() {
  const { t } = useTranslation();
  return (
    <Link to="/support" className={LINK}>
      {t('support.toSupport')}
    </Link>
  );
}

/**
 * It asks first, because each opening is written down. So no reload and no "Back" opens anything.
 * What was opened is only here, and gone once somebody leaves the page.
 */
function OneForSupport({ request, status, onSessionChanged }: SupportProps & { request: string }) {
  const { t } = useTranslation();
  const location = useLocation();
  const from = location.state as { reference?: string } | null;
  const [opened, setOpened] = useState<SupportOpened>();
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<'openFailed' | 'gone'>();
  const hasLeft = useRef(false);
  useEffect(() => {
    hasLeft.current = false;
    return () => {
      hasLeft.current = true;
    };
  }, []);

  async function open() {
    setBusy(true);
    setProblem(undefined);
    const answer = await openForSupport(request).catch(() => 'problem' as const);
    if (hasLeft.current) {
      return;
    }
    setBusy(false);
    if (typeof answer === 'object') {
      setOpened(answer);
      return;
    }
    setProblem(answer === 'not-found' ? 'gone' : 'openFailed');
    if (answer !== 'problem') {
      // It can also be that the session has ended, because the server says the same then.
      onSessionChanged();
    }
  }

  if (opened) {
    const title = t('support.requestTitle', { reference: opened.request.reference });
    return (
      <Page key="opened" title={title} {...status}>
        <OpenedForSupport opened={opened} />
        <TextButton
          label={t('support.openAgain')}
          onClick={() => {
            setOpened(undefined);
          }}
        />
        <ToSupport />
      </Page>
    );
  }
  return (
    <Page
      key="ask"
      title={
        from?.reference
          ? t('support.askTitle', { reference: from.reference })
          : t('support.askTitleUnknown')
      }
      {...status}
    >
      <p>{t('support.ask')}</p>
      <MainButton
        label={t(busy ? 'support.opening' : 'support.open')}
        busy={busy}
        onClick={() => void open()}
      />
      <Problem text={problem && t(`support.${problem}`)} />
      <ToSupport />
    </Page>
  );
}
