import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { OldPractice } from '../../api/directory';
import { groupPhone } from '../../shared/phone';

const FIELDS = ['name', 'suburb', 'state', 'phone', 'listing'] as const;
type Details = Pick<OldPractice, (typeof FIELDS)[number]>;

/** What an entry says, or will say. The web page is only a link, and we never open it. */
export function EntryDetails({ of, children }: { of: Details; children?: ReactNode }) {
  const { t } = useTranslation();
  const shown = {
    name: of.name,
    suburb: of.suburb,
    state: t(`settings.states.${of.state}`),
    phone: groupPhone(of.phone),
    // Only an address of the web, so that a press can't start anything else.
    listing: of.listing.startsWith('https://') && (
      <a
        href={of.listing}
        target="_blank"
        rel="noopener noreferrer"
        className="rounded text-act underline"
      >
        {t('directory.openListing', { address: of.listing })}
      </a>
    ),
  };
  return (
    <dl className="grid gap-2">
      {FIELDS.map((field) => (
        <Detail key={field} label={t(`directory.field.${field}`)}>
          {shown[field]}
        </Detail>
      ))}
      {children}
    </dl>
  );
}

export function Detail({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div>
      <dt className="text-sm text-soft">{label}</dt>
      <dd className="font-semibold wrap-anywhere">{children}</dd>
    </div>
  );
}
