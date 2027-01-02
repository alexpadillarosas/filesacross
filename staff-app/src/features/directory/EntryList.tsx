import { useTranslation } from 'react-i18next';
import type { OldPractice } from '../../api/directory';
import { groupPhone } from '../../shared/phone';
import { TextButton } from '../../shared/TextButton';

interface EntryListProps {
  entries: OldPractice[];
  text: 'place' | 'use';
  busy?: boolean;
  onChoose: (entry: OldPractice) => void;
}

/** Entries to choose one from. */
export function EntryList({ entries, text, busy = false, onChoose }: EntryListProps) {
  const { t } = useTranslation();
  return (
    <ul className="grid gap-3">
      {entries.map((entry) => (
        <li key={entry.id} className="grid gap-1 rounded-xl border border-line px-4 py-3">
          <div className="grid wrap-anywhere">
            <TextButton
              label={t(`directory.${text}`, {
                name: entry.name,
                suburb: entry.suburb,
                state: entry.state,
              })}
              busy={busy}
              onClick={() => {
                onChoose(entry);
              }}
            />
          </div>
          <p className="text-sm text-soft">{groupPhone(entry.phone)}</p>
        </li>
      ))}
    </ul>
  );
}
