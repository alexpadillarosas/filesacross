import { useTranslation } from 'react-i18next';

interface ListingLinkProps {
  address: string;
  text: 'call.openListing' | 'call.openPage' | 'call.openEntryListing' | 'call.openAddedPage';
}

/** Only a person opens the page, never we, and only an address of the web can be opened. */
export function ListingLink({ address, text }: ListingLinkProps) {
  const { t } = useTranslation();
  return (
    address.startsWith('https://') && (
      <a
        href={address}
        target="_blank"
        rel="noopener noreferrer"
        className="justify-self-start rounded text-act underline wrap-anywhere"
      >
        {t(text, { address })}
      </a>
    )
  );
}
