import { useEffect, useState, useSyncExternalStore } from 'react';
import { FormVisit } from './features/form/FormVisit';
import { createVisit } from './features/form/visit';
import { StatusPage } from './features/status/StatusPage';

/** One page without addresses of its own, so that the browser's history holds nothing about a form. */
export function App() {
  const [store] = useState(createVisit);
  const visit = useSyncExternalStore(store.subscribe, store.now);
  useEffect(() => store.start(), [store]);
  return visit.place.at === 'nowhere' ? (
    <StatusPage />
  ) : (
    <FormVisit visit={visit} place={visit.place} store={store} />
  );
}
