import { useTranslation } from 'react-i18next';
import type { PracticeStop, PracticeStops, StopKind } from '../../api/practiceStops';
import { groupAbn } from '../../shared/abn';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';

type Kind = PracticeStop['kind'];

/** Each can be stopped and go on without the other one. */
const KINDS = [
  { kind: 'SUSPENDED', begin: 'suspend', finish: 'end' },
  { kind: 'NO_NEW_REQUESTS', begin: 'stopNew', finish: 'allowNew' },
] as const satisfies { kind: Kind; begin: StopKind; finish: StopKind }[];

/** The newest one, also when it is over. */
export const newestStop = ({ stops }: PracticeStops, kind: Kind): PracticeStop | undefined =>
  stops.find((stop) => stop.kind === kind);

/** The one that is open. */
export const openStop = ({ stops }: PracticeStops, kind: Kind): PracticeStop | undefined =>
  stops.find((stop) => stop.kind === kind && !stop.endedAt);

/** In large letters, because one wrong practice would be stopped as a whole. */
export function WhichPractice({ practice }: { practice: PracticeStops }) {
  const { t } = useTranslation();
  const { name, abn, state } = practice;
  return (
    <div className="grid gap-1">
      <h2 className="text-2xl font-bold wrap-anywhere">{name}</h2>
      <p className="text-lg">{t('practices.abn', { abn: groupAbn(abn) })}</p>
      {state && <p className="text-lg">{t(`settings.states.${state}`)}</p>}
    </div>
  );
}

interface StopFactsProps {
  practice: PracticeStops;
  onAsk: (kind: StopKind) => void;
}

/** What is stopped now, with the button that changes it, and what was stopped before. */
export function StopFacts({ practice, onAsk }: StopFactsProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const ended = practice.stops.filter(({ endedAt }) => endedAt);
  return (
    <>
      <WhichPractice practice={practice} />
      {KINDS.map(({ kind, begin, finish }) => {
        const stop = openStop(practice, kind);
        const next = stop ? finish : begin;
        return (
          <section key={kind} className="grid justify-items-start gap-2">
            <h3 className="font-semibold">{t(`stops.of.${kind}`)}</h3>
            {stop ? (
              <div className="grid gap-1 rounded-xl bg-needbg px-4 py-3 wrap-anywhere text-need">
                <p>
                  {t(`stops.since.${kind}`, {
                    moment: momentText(stop.startedAt),
                    by: stop.startedBy ?? t('stops.unknown'),
                  })}
                </p>
                <p>{t('stops.reasonWas', stop)}</p>
              </div>
            ) : (
              <p>{t(`stops.no.${kind}`)}</p>
            )}
            <TextButton
              label={t(`stops.ask.${next}`)}
              onClick={() => {
                onAsk(next);
              }}
            />
          </section>
        );
      })}
      <section className="grid gap-2">
        <h3 className="font-semibold">{t('stops.before')}</h3>
        {ended.length === 0 && <p>{t('stops.none')}</p>}
        <ul className="grid gap-3">
          {ended.map((stop) => (
            <li key={stop.id} className="grid gap-1 border-t border-line pt-2 wrap-anywhere">
              <p className="font-semibold">{t(`stops.of.${stop.kind}`)}</p>
              <p className="text-sm">
                {t('stops.from', {
                  moment: momentText(stop.startedAt),
                  by: stop.startedBy ?? t('stops.unknown'),
                })}
              </p>
              <p className="text-sm">
                {t('stops.to', {
                  moment: momentText(stop.endedAt ?? ''),
                  by: stop.endedBy ?? t('stops.unknown'),
                })}
              </p>
              <p>{t('stops.reasonWas', stop)}</p>
            </li>
          ))}
        </ul>
      </section>
    </>
  );
}
