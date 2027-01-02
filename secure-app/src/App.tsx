import { lazy, Suspense, useEffect, useState, useSyncExternalStore } from 'react';
import { FormVisit } from './features/form/FormVisit';
import { createVisit } from './features/form/visit';
import { keepLink, partOf } from './features/link/address';
import { LinkPage } from './features/link/LinkPage';
import { ReferencePage } from './features/link/ReferencePage';
import { pageAddressIn } from './features/public-page/address';
import { Opening } from './features/public-page/Opening';
import { SystemStatus } from './features/status/SystemStatus';

/** Loaded only for its own addresses, so that nobody else waits for it. */
const PublicPage = lazy(() =>
  import('./features/public-page/PublicPage').catch(() => ({
    default: () => (
      <Opening
        onAgain={() => {
          window.location.reload();
        }}
      />
    ),
  })),
);

/** The public page of a practice has nothing to do with the links and forms of this app. */
export function App() {
  const [address] = useState(() => pageAddressIn(window.location));
  return address === undefined ? (
    <LinksAndForms />
  ) : (
    <Suspense fallback={<Opening />}>
      <PublicPage address={address} />
    </Suspense>
  );
}

/**
 * What the address is for. A link that Old Practices get and a form that somebody signs know nothing
 * of each other: opening one never closes the other.
 */
function LinksAndForms() {
  const [part, setPart] = useState(() => partOf(window.location));
  /** Goes up with every Reference, because an address that is typed again loads nothing. */
  const [times, setTimes] = useState(0);
  useEffect(() => {
    // A pasted address can change only what comes after "#".
    const onAddress = () => {
      setPart(partOf(window.location));
      setTimes((before) => before + 1);
    };
    window.addEventListener('hashchange', onAddress);
    return () => {
      window.removeEventListener('hashchange', onAddress);
    };
  }, []);
  /** A Request that was opened with its Reference is the same from then on as one from a link. */
  const showLink = (link: string) => {
    keepLink(link);
    setPart('link');
  };
  switch (part) {
    case 'link':
      return <LinkPage />;
    case 'reference':
      return <ReferencePage key={times} onOpened={showLink} />;
    case 'form':
      return <SignerPage onOpened={showLink} />;
  }
}

/**
 * One page without addresses of its own, so that the browser's history holds nothing about a form.
 * Without a form, it is for Old Practices that typed only the address of this page.
 */
function SignerPage({ onOpened }: { onOpened: (link: string) => void }) {
  const [store] = useState(createVisit);
  const visit = useSyncExternalStore(store.subscribe, store.now);
  useEffect(() => store.start(), [store]);
  return visit.place.at === 'nowhere' ? (
    <ReferencePage onOpened={onOpened}>
      <SystemStatus />
    </ReferencePage>
  ) : (
    <FormVisit visit={visit} place={visit.place} store={store} />
  );
}
