import { useEffect, useState, useSyncExternalStore } from 'react';
import { FormVisit } from './features/form/FormVisit';
import { createVisit } from './features/form/visit';
import { partOf } from './features/link/address';
import { LinkPage } from './features/link/LinkPage';
import { ReferencePage } from './features/link/ReferencePage';
import { StatusPage } from './features/status/StatusPage';

/**
 * What the address is for. A link that Old Practices get and a form that somebody signs know nothing
 * of each other: opening one never closes the other.
 */
export function App() {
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
  switch (part) {
    case 'link':
      return <LinkPage />;
    case 'reference':
      return <ReferencePage key={times} />;
    case 'form':
      return <SignerPage />;
  }
}

/** One page without addresses of its own, so that the browser's history holds nothing about a form. */
function SignerPage() {
  const [store] = useState(createVisit);
  const visit = useSyncExternalStore(store.subscribe, store.now);
  useEffect(() => store.start(), [store]);
  return visit.place.at === 'nowhere' ? (
    <StatusPage />
  ) : (
    <FormVisit visit={visit} place={visit.place} store={store} />
  );
}
