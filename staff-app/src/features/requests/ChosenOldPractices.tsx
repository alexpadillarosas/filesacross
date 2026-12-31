import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { OldPractice } from '../../api/directory';
import type { PreparedRequest } from '../../api/requests';
import { News } from '../../shared/News';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { otherName } from './form';

interface ChosenOldPracticesProps {
  chosen: OldPractice[];
  /** Those that are saved already, with their References. */
  requests: PreparedRequest[];
  busy: boolean;
  onAdd: () => void;
  onRemove: (one: OldPractice) => void;
  problem: string | undefined;
  problemTakesFocus: boolean;
}

/** The Old Practices that the form will name. Each gets its own Request. */
export function ChosenOldPractices(props: ChosenOldPracticesProps) {
  const { chosen, requests, busy, onAdd, onRemove, problem, problemTakesFocus } = props;
  const { t } = useTranslation();
  const [removed, setRemoved] = useState<{ place: string; times: number }>();
  // The Record is here already, so the form doesn't name them.
  const complete = requests.filter(({ status }) => status === 'COMPLETE');
  const placeOf = ({ name, suburb, state }: OldPractice) =>
    t('directory.place', { name, suburb, state });
  return (
    <section className="grid gap-3">
      <h2 className="font-bold">{t('request.oldPractices')}</h2>
      <p>{t('request.oldPracticesHelp')}</p>
      {/* The button that was pressed is gone, so the focus needs another place. */}
      <News
        // A new one each time, because two can have the same name.
        key={removed?.times}
        takesFocus
        text={removed && t('request.removed', { place: removed.place })}
      />
      {chosen.length > 0 && (
        <ul className="grid gap-3">
          {chosen.map((one) => {
            const request = requests.find(
              ({ status, oldPractice }) => status !== 'CLOSED' && oldPractice.id === one.id,
            );
            const place = placeOf(one);
            const other = otherName(one, chosen);
            return (
              <li
                key={one.id}
                className="grid gap-1 rounded-xl border border-line px-4 py-3 wrap-anywhere"
              >
                <p className="font-semibold">{place}</p>
                <p className="text-sm text-soft">{groupPhone(one.phone)}</p>
                {request && (
                  <p className="text-sm">
                    {t('request.reference', { reference: request.reference })}
                  </p>
                )}
                {(one.rejected ?? other) && (
                  <p className="rounded-xl bg-needbg px-4 py-3 text-need">
                    {other
                      ? t('request.entry.twice', { old: one.name, staying: other.name })
                      : t('request.entry.rejected')}
                  </p>
                )}
                <TextButton
                  label={t('request.remove', { place })}
                  busy={busy}
                  onClick={() => {
                    setRemoved({ place, times: (removed?.times ?? 0) + 1 });
                    onRemove(one);
                  }}
                />
              </li>
            );
          })}
        </ul>
      )}
      {complete.length > 0 && (
        <ul className="grid gap-1 text-sm">
          {complete.map(({ id, reference, oldPractice }) => (
            <li key={id} className="wrap-anywhere">
              {t('request.arrived', {
                place: placeOf(oldPractice),
                reference,
                status: t('request.status.COMPLETE'),
              })}
            </li>
          ))}
        </ul>
      )}
      <Problem takesFocus={problemTakesFocus} text={problem} />
      <TextButton
        label={t(chosen.length > 0 ? 'request.addAnother' : 'request.add')}
        busy={busy}
        onClick={onAdd}
      />
    </section>
  );
}
