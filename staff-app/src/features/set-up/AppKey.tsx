import { useTranslation } from 'react-i18next';
import type { OpenedSetUp } from '../../api/setUp';
import { authenticatorAddress } from './address';
import { QrCode } from '../../shared/QrCode';

/** The key of an authenticator app, to scan or to type. */
export function AppKey({ account }: { account: OpenedSetUp }) {
  const { t } = useTranslation();
  return (
    <>
      <p className="break-words text-soft">{t('setUp.account', { email: account.email })}</p>

      <h2 className="font-bold">{t('setUp.scan')}</h2>
      <p>{t('setUp.scanHelp')}</p>
      <QrCode
        text={authenticatorAddress(t('product'), account.email, account.key)}
        label={t('setUp.picture')}
      />
      <p>
        {t('setUp.keyHelp')}{' '}
        <code className="block pt-1 font-mono font-semibold">
          {account.key.match(/.{1,4}/g)?.join(' ')}
        </code>
      </p>
    </>
  );
}
