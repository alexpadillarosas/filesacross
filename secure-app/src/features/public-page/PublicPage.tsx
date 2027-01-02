import { practiceColours } from '@filesacross/ui-tokens/practiceColour';
import { useEffect, useState, useSyncExternalStore, type CSSProperties } from 'react';
import { useTranslation } from 'react-i18next';
import type { OpenPage } from '../../api/publicPages';
import { Page } from '../../layout/Page';
import { Warning } from '../../shared/Warning';
import { Opening } from './Opening';
import { createPageVisit } from './visit';

const STEPS = ['who', 'sign', 'ask'] as const;

/**
 * Where the patients of a practice start. When it can't be used, it never says why, and neither the
 * name of a practice nor its number.
 *
 * @param address what stands after "/p/"
 */
export default function PublicPage({ address }: { address: string }) {
  const { t } = useTranslation();
  const [visit] = useState(() => createPageVisit(address));
  const view = useSyncExternalStore(visit.subscribe, visit.now);
  useEffect(() => visit.start(), [visit]);
  const { place, warning, unreachable } = view;
  switch (place.at) {
    case 'opening':
      return <Opening />;
    case 'not-opened':
      return <Opening onAgain={visit.openAgain} />;
    case 'not-available':
      return (
        <Page title={t('page.none.title')}>
          <p>{t('page.none.text')}</p>
        </Page>
      );
    case 'shown':
      return (
        <>
          <Shown page={place.page} />
          {warning?.isLast && (
            <Warning
              title={t('page.warning.lastTitle')}
              text={t('page.warning.last', { count: warning.minutes })}
              problem={undefined}
              button={t('page.warning.goOn')}
              onPress={visit.seenLast}
            />
          )}
          {warning?.isLast === false && (
            <Warning
              title={t('page.warning.title')}
              text={t('page.warning.text', { count: warning.minutes })}
              problem={unreachable ? t('page.warning.notSent') : undefined}
              button={t('page.warning.stay')}
              onPress={visit.needMoreTime}
            />
          )}
        </>
      );
  }
}

function Shown({ page }: { page: OpenPage }) {
  const { t } = useTranslation();
  const { name, phone, colour } = page;
  return (
    // Nobody checked the colour, so only shades of it are used that can be read.
    <div style={colour ? (practiceColours(colour) as CSSProperties) : undefined}>
      <Page title={name}>
        <div aria-hidden="true" className="h-2 rounded-xl bg-act" />
        <h2 className="text-xl font-bold">{t('page.how.title')}</h2>
        <ol className="grid list-decimal gap-2 pl-6">
          {STEPS.map((step) => (
            <li key={step}>{t(`page.how.${step}`, { name })}</li>
          ))}
        </ol>
        <p>
          {t('page.phone')}{' '}
          <a href={`tel:${phone.replace(/\D/g, '')}`} className="rounded py-1 text-act underline">
            {t('page.call', { phone })}
          </a>
        </p>
      </Page>
    </div>
  );
}
