import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { MakePasskey, type MadePasskey } from '../../shared/MakePasskey';
import { UsePasskey } from '../../shared/UsePasskey';

interface PasskeySetUpProps {
  email: string;
  onStep: (step: string) => void;
  /** "again": from the beginning, because it isn't known how far it went. */
  onEnd: (result: 'done' | 'maybe-done' | 'link-refused' | 'again') => void;
}

/** Two passkeys with a link of the private command. Each is made, and then used once. */
export function PasskeySetUp({ email, onStep, onEnd }: PasskeySetUpProps) {
  const { t } = useTranslation();
  const [number, setNumber] = useState<1 | 2>(1);
  const [made, setMade] = useState<MadePasskey>();
  // Without an answer to the last step, the link may be used up because it worked.
  const isLastStep = number === 2 && made !== undefined;

  return (
    <>
      <p className="wrap-anywhere">{t('setUp.account', { email })}</p>
      <h2 className="font-bold">{t('passkeys.number', { number })}</h2>
      {made ? (
        <UsePasskey
          key={made.id}
          where="link"
          passkey={made}
          endsOldWay={isLastStep}
          onUsed={(finished) => {
            if (finished) {
              onEnd('done');
              return;
            }
            setMade(undefined);
            setNumber(2);
            onStep('second');
          }}
          onEnd={(reason) => {
            if (reason === 'link-refused') {
              onEnd(isLastStep ? 'maybe-done' : reason);
            } else {
              onEnd('again');
            }
          }}
          onStartAgain={() => {
            onEnd('again');
          }}
        />
      ) : (
        <MakePasskey
          key={number}
          where="link"
          proof="none"
          onStep={(step) => {
            onStep(`${String(number)} ${step}`);
          }}
          onMade={(passkey) => {
            setMade(passkey);
            onStep(`${String(number)} use`);
          }}
          onEnd={(reason) => {
            onEnd(reason === 'link-refused' ? reason : 'again');
          }}
        />
      )}
    </>
  );
}
