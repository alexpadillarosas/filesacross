import { useEffect, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, Navigate, Route, Routes, useLocation, useNavigate } from 'react-router';
import type { NewCodes } from './api/recoveryCodes';
import { SignOut } from './features/home/SignOut';
import { NewPracticeForm } from './features/practices/NewPracticeForm';
import { PracticeList } from './features/practices/PracticeList';
import { FirstCodes } from './features/security/FirstCodes';
import { ForgetComputers } from './features/security/ForgetComputers';
import { RenewCodes } from './features/security/RenewCodes';
import { SaveCodes } from './features/security/SaveCodes';
import { NewApp } from './features/set-up/NewApp';
import { SetUpPage } from './features/set-up/SetUpPage';
import { SignInForm } from './features/sign-in/SignInForm';
import { Page } from './layout/Page';
import { useSession } from './shared/useSession';

const LINK = 'justify-self-start rounded py-1 text-act underline';

export function App() {
  return (
    <Routes>
      <Route path="/" element={<Start screen="home" />} />
      <Route path="/security" element={<Start screen="security" />} />
      <Route path="/practices" element={<Start screen="practices" />} />
      <Route path="/set-up" element={<SetUp />} />
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}

interface Status {
  status?: string | undefined;
  statusKind?: 'neutral' | 'problem';
}

/** What is shown depends only on what the server says, never on where the browser has been. */
function Start({ screen }: { screen: 'home' | 'security' | 'practices' }) {
  const { t, i18n } = useTranslation();
  const { session, isSuperAdmin, problem, endsAt, checkAgain, signedOut } = useSession();
  const time = endsAt?.toLocaleTimeString(i18n.language, { hour: 'numeric', minute: '2-digit' });
  const news = [
    ...(problem ? [t('status.problem')] : []),
    ...(time ? [t('session.warning', { time })] : []),
  ];
  const status: Status =
    news.length > 0
      ? { status: news.join(' '), statusKind: 'problem' }
      : { status: session === 'checking' ? t('status.checking') : undefined };
  switch (session) {
    case 'checking':
      return <Page key={session} title={t('product')} {...status} />;
    case 'signed-out':
      return (
        <Page key={session} title={t('signIn.title')} {...status}>
          <SignInForm onSignedIn={checkAgain} />
        </Page>
      );
    case 'new-app':
      return (
        <StepPage key={session} title={t('newApp.title')} status={status}>
          {(onStep) => (
            <>
              <NewApp onStep={onStep} onChanged={checkAgain} />
              <SignOut onSignedOut={signedOut} />
            </>
          )}
        </StepPage>
      );
    case 'save-codes':
      return (
        <StepPage key={session} title={t('recovery.title')} status={status}>
          {(onStep) => (
            <>
              <FirstCodes onStep={onStep} onChanged={checkAgain} />
              <SignOut onSignedOut={signedOut} />
            </>
          )}
        </StepPage>
      );
    case 'signed-in':
      if (screen === 'security') {
        return <Security status={status} onSessionChanged={checkAgain} />;
      }
      if (screen === 'practices' && isSuperAdmin) {
        return <Practices status={status} onSessionChanged={checkAgain} />;
      }
      return (
        <Page key="home" title={t('home.title')} {...status}>
          {isSuperAdmin ? (
            <Link to="/practices" className={LINK}>
              {t('practices.title')}
            </Link>
          ) : (
            <p>{t('home.empty')}</p>
          )}
          <Link to="/security" className={LINK}>
            {t('home.security')}
          </Link>
          <SignOut onSignedOut={signedOut} />
        </Page>
      );
  }
}

interface StepPageProps {
  title: string;
  status: Status;
  children: (onStep: (step: string) => void) => ReactNode;
}

/** A page that tells when what it shows changes under the same title. */
function StepPage({ title, status, children }: StepPageProps) {
  const [step, setStep] = useState('start');
  return (
    <Page title={title} step={step} {...status}>
      {children(setStep)}
    </Page>
  );
}

interface SignedInProps {
  status: Status;
  onSessionChanged: () => void;
}

/** The list of practices, and the form for a new one. */
function Practices({ status, onSessionChanged }: SignedInProps) {
  const { t } = useTranslation();
  const [adding, setAdding] = useState(false);
  const [news, setNews] = useState<string>();
  const backToList = (text?: string) => {
    setAdding(false);
    setNews(text);
  };
  if (adding) {
    return (
      <Page key="new" title={t('newPractice.title')} {...status}>
        <NewPracticeForm
          onCreated={(name) => {
            backToList(t('practices.created', { name }));
          }}
          onCreatedEarlier={(name) => {
            backToList(t('practices.createdEarlier', { name }));
          }}
          onSessionChanged={onSessionChanged}
          onBack={() => {
            backToList();
          }}
        />
      </Page>
    );
  }
  return (
    <Page key="list" title={t('practices.title')} {...(status.status ? status : { status: news })}>
      <PracticeList
        onAdd={() => {
          setAdding(true);
        }}
        onSessionChanged={onSessionChanged}
      />
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </Page>
  );
}

function Security({ status, onSessionChanged }: SignedInProps) {
  const { t } = useTranslation();
  const [made, setMade] = useState<NewCodes>();
  const [ended, setEnded] = useState<'done' | 'replaced'>();
  if (made) {
    return (
      <Page title={t('recovery.title')} {...status}>
        <SaveCodes
          made={made}
          earlierGone
          onEnd={(result) => {
            if (result === 'session-changed') {
              onSessionChanged();
            } else {
              setMade(undefined);
              setEnded(result === 'saved' ? 'done' : result);
            }
          }}
        />
      </Page>
    );
  }
  const texts = { done: t('recovery.done'), replaced: t('recovery.replaced') };
  const news: Status =
    ended && !status.status
      ? { status: texts[ended], statusKind: ended === 'done' ? 'neutral' : 'problem' }
      : status;
  return (
    <Page title={t('security.title')} {...news}>
      <RenewCodes
        onMade={(codes) => {
          setEnded(undefined);
          setMade(codes);
        }}
        onSessionChanged={onSessionChanged}
      />
      <hr className="border-line" />
      <ForgetComputers onSessionChanged={onSessionChanged} />
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </Page>
  );
}

/** The part of the link after "#" is a secret, so it leaves the address and the history at once. */
function SetUp() {
  const { hash } = useLocation();
  const navigate = useNavigate();
  const [token, setToken] = useState(hash.slice(1));
  // Another link, opened in the same tab.
  if (hash.length > 1 && hash.slice(1) !== token) {
    setToken(hash.slice(1));
  }
  useEffect(() => {
    if (hash) {
      void navigate('/set-up', { replace: true });
    }
  }, [hash, navigate]);
  return (
    <SetUpPage key={token} token={token} onDone={() => void navigate('/', { replace: true })} />
  );
}
