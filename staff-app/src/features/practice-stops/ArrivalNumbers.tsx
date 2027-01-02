import { useEffect, useId, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { findArrivals, type ArrivalCount } from '../../api/practiceStops';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';

interface ArrivalNumbersProps {
  practice: string;
  onSessionChanged: () => void;
}

/** How often a Record arrived another way, and never whose. Here until the page with all numbers (6.5). */
export function ArrivalNumbers({ practice, onSessionChanged }: ArrivalNumbersProps) {
  const { t, i18n } = useTranslation();
  const [found, setFound] = useState<ArrivalCount[] | 'not-found' | 'failed'>();
  const [round, setRound] = useState(0);
  const title = useRef<HTMLHeadingElement>(null);
  const id = useId();
  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await findArrivals(practice, signal).catch(() => 'failed' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === 'session-changed') {
        onSessionChanged();
      }
      setFound(answer === 'session-changed' ? 'failed' : answer);
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [practice, round, onSessionChanged]);
  const row = (name: string, count: number, isTotal = false) => (
    <tr key={name} className={`border-t border-line ${isTotal ? 'font-semibold' : ''}`}>
      <th scope="row" className={`py-2 pr-6 text-left ${isTotal ? '' : 'font-normal'}`}>
        {name}
      </th>
      <td className="py-2 text-right">{count.toLocaleString(i18n.language)}</td>
    </tr>
  );
  const texts = { 'not-found': t('people.notFound'), failed: t('stops.loadFailed') };
  return (
    <section aria-labelledby={id} className="grid justify-items-start gap-2">
      <h3 ref={title} id={id} tabIndex={-1} className="font-semibold">
        {t('stops.arrivals.heading')}
      </h3>
      <p className="text-sm text-soft">{t('stops.arrivals.help')}</p>
      <p aria-live="polite" className={found ? 'sr-only' : undefined}>
        {!found && t('stops.arrivals.loading')}
        {Array.isArray(found) && t('stops.arrivals.loaded')}
      </p>
      <Problem text={typeof found === 'string' ? texts[found] : undefined} />
      {found === 'failed' && (
        <TextButton
          label={t('stops.again')}
          onClick={() => {
            // This button goes.
            title.current?.focus();
            setFound(undefined);
            setRound((before) => before + 1);
          }}
        />
      )}
      {Array.isArray(found) && (
        <table aria-labelledby={id}>
          <tbody>
            {found.map(({ route, count }) => row(t(`arrived.route.${route}`), count))}
            {row(
              t('stops.arrivals.total'),
              found.reduce((sum, { count }) => sum + count, 0),
              true,
            )}
          </tbody>
        </table>
      )}
    </section>
  );
}
