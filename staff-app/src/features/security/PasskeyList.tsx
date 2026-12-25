import { useTranslation } from 'react-i18next';
import type { Passkey, Passkeys } from '../../api/passkeys';
import { TextButton } from '../../shared/TextButton';
import { MainButton } from '../../shared/MainButton';
import { useDateText } from '../../shared/useDateText';

const NEEDED = 2;

interface PasskeyListProps {
  all: Passkeys;
  onAdd: () => void;
  onUse: (passkey: Passkey) => void;
  onRemove: (passkey: Passkey) => void;
}

/** The passkeys of the Super Admin, and what can be done with each. */
export function PasskeyList({ all, onAdd, onUse, onRemove }: PasskeyListProps) {
  const { t } = useTranslation();
  const dateText = useDateText();
  const { complete, passkeys } = all;
  const used = passkeys.filter((one) => one.lastUsedAt).length;
  return (
    <section className="grid gap-5">
      <h2 className="font-bold">{t('passkeys.part')}</h2>
      <p>{t('passkeys.help')}</p>
      <p>{t(complete ? 'passkeys.complete' : 'passkeys.start')}</p>
      {passkeys.length > 0 && (
        <ul className="grid gap-3">
          {passkeys.map((one) => {
            const { id, name, canBeCopied, addedAt, lastUsedAt, ofThisSession } = one;
            const others = used - (lastUsedAt ? 1 : 0);
            return (
              <li key={id} className="grid gap-1 rounded-xl border border-line px-4 py-3">
                <h3 className="font-bold wrap-anywhere">{name}</h3>
                <p className="text-sm text-soft">
                  {t('passkeys.added', { date: dateText(addedAt) })}
                </p>
                <p className={`text-sm ${lastUsedAt ? 'text-soft' : 'font-semibold text-need'}`}>
                  {lastUsedAt
                    ? t('passkeys.lastUsed', { date: dateText(lastUsedAt) })
                    : t('passkeys.notUsed')}
                </p>
                {ofThisSession && <p className="text-sm">{t('passkeys.ofThisSession')}</p>}
                <p className="text-sm">
                  {t(canBeCopied ? 'passkeys.canBeCopied' : 'passkeys.staysOnDevice')}
                </p>
                {!lastUsedAt && (
                  <TextButton
                    label={t('passkeys.useOf', { name })}
                    onClick={() => {
                      onUse(one);
                    }}
                  />
                )}
                {(!complete || others >= NEEDED) && (
                  <TextButton
                    label={t('passkeys.removeOf', { name })}
                    onClick={() => {
                      onRemove(one);
                    }}
                  />
                )}
              </li>
            );
          })}
        </ul>
      )}
      {passkeys.length < (complete ? NEEDED + 1 : NEEDED) && (
        <MainButton label={t('passkeys.add')} onClick={onAdd} />
      )}
    </section>
  );
}
