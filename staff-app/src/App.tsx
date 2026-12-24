import { useEffect, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Navigate, Route, Routes, useLocation, useNavigate } from 'react-router';
import { SignOut } from './features/home/SignOut';
import { SetUpPage } from './features/set-up/SetUpPage';
import { SignInForm } from './features/sign-in/SignInForm';
import { Page } from './layout/Page';
import { useSession } from './shared/useSession';

export function App() {
  return (
    <Routes>
      <Route path="/" element={<Start />} />
      <Route path="/set-up" element={<SetUp />} />
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}

/** What is shown depends only on what the server says, never on where the browser has been. */
function Start() {
  const { t } = useTranslation();
  const { session, problem, signedIn, signedOut } = useSession();
  const status = problem
    ? ({ status: t('status.problem'), statusKind: 'problem' } as const)
    : { status: session === 'checking' ? t('status.checking') : undefined };
  switch (session) {
    case 'checking':
      return <Page key={session} title={t('product')} {...status} />;
    case 'signed-out':
      return (
        <Page key={session} title={t('signIn.title')} {...status}>
          <SignInForm onSignedIn={signedIn} />
        </Page>
      );
    case 'signed-in':
      return (
        <Page key={session} title={t('home.title')} {...status}>
          <p>{t('home.empty')}</p>
          <SignOut onSignedOut={signedOut} />
        </Page>
      );
  }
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
