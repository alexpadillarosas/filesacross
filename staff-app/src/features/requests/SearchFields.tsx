import { useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Field } from '../../shared/Field';
import { TextButton } from '../../shared/TextButton';
import { Tick } from '../../shared/Tick';
import { useNamesHidden } from '../../shared/useNamesHidden';
import { isActive, type RequestStatus } from './keptSearch';
import type { useSearch } from './useSearch';

/** In the order in which a Request gets them. One that the server has and that isn't here doesn't compile. */
const ALL: Record<RequestStatus, true> = {
  WAITING_FOR_SIGNATURE: true,
  NEW_FROM_WEBSITE: true,
  READY_TO_SEND: true,
  SENT: true,
  OPENED: true,
  CANNOT_UPLOAD: true,
  REFUSED: true,
  BEING_CHECKED: true,
  RECEIVED: true,
  NOT_COLLECTED: true,
  COMPLETE: true,
  CLOSED: true,
};
const STATUSES = Object.keys(ALL) as RequestStatus[];

/** The words, the statuses, what is chosen, and one button that clears everything. */
export function SearchFields({ of }: { of: ReturnType<typeof useSearch> }) {
  const { now, change, clear } = of;
  const { t } = useTranslation();
  const form = useRef<HTMLFormElement>(null);
  const [isOpen, setOpen] = useState(false);
  const { areHidden } = useNamesHidden();
  /** Of the field. */
  const [hasFocus, setFocus] = useState(false);
  const { text, statuses } = now;
  const isTextHidden = areHidden && !hasFocus && text !== '';
  const chosen = STATUSES.filter((status) => statuses.includes(status));
  return (
    <form
      ref={form}
      role="search"
      className="grid gap-3"
      onSubmit={(event) => {
        // It searches by itself, and what is typed must not go into the address.
        event.preventDefault();
      }}
    >
      <div
        className="grid gap-1"
        onFocus={() => {
          setFocus(true);
        }}
        onBlur={() => {
          setFocus(false);
        }}
      >
        <Field
          kind="text"
          label={t('search.label')}
          help={t('search.help')}
          autoComplete="off"
          // Not only covered: whoever looks at the page or copies it finds no name.
          value={isTextHidden ? '' : text}
          onChange={(typed) => {
            change({ text: typed, statuses });
          }}
        />
        {isTextHidden && <p className="text-sm">{t('search.hidden')}</p>}
      </div>
      <details
        className="rounded-xl border border-line px-4 py-2"
        onToggle={(event) => {
          setOpen(event.currentTarget.open);
        }}
      >
        <summary className="cursor-pointer rounded py-1 font-semibold text-act">
          {t('search.statuses')}
        </summary>
        {isOpen && (
          <fieldset className="grid gap-3 py-2 sm:grid-cols-2 lg:grid-cols-3">
            <legend className="sr-only">{t('search.statuses')}</legend>
            {STATUSES.map((status) => (
              <Tick
                key={status}
                label={t(`request.status.${status}`)}
                checked={statuses.includes(status)}
                onChange={(isChosen) => {
                  const others = statuses.filter((one) => one !== status);
                  change({ text, statuses: isChosen ? [...others, status] : others });
                }}
              />
            ))}
          </fieldset>
        )}
      </details>
      {chosen.length > 0 && (
        <p className="font-semibold">
          {t('search.chosen', {
            statuses: chosen.map((status) => t(`request.status.${status}`)).join(', '),
          })}
        </p>
      )}
      {isActive(now) && (
        <TextButton
          label={t('search.clear')}
          onClick={() => {
            clear();
            // The button is gone, so the keyboard goes on here.
            form.current?.querySelector('input')?.focus();
          }}
        />
      )}
    </form>
  );
}
