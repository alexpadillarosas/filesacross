import { useLayoutEffect } from 'react';
import { useTranslation } from 'react-i18next';
import { Page } from '../../layout/Page';
import { removeReference } from './address';

/**
 * For whoever typed a Reference on the website. It says the same for every one, and doesn't show it.
 * Story 3.6 lets people go on from here.
 */
export function ReferencePage() {
  const { t } = useTranslation();
  useLayoutEffect(removeReference, []);
  return (
    <Page title={t('reference.title')}>
      <p>{t('reference.text')}</p>
    </Page>
  );
}
