import { useEffect, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { listPasskeys, type Passkey, type Passkeys } from './api/passkeys';
import { PasskeyList } from './features/security/PasskeyList';
import { RemovePasskey } from './features/security/RemovePasskey';
import { Page } from './layout/Page';
import { LINK } from './shared/link';
import { MainButton } from './shared/MainButton';
import { MakePasskey, type MadePasskey } from './shared/MakePasskey';
import { Problem } from './shared/Problem';
import type { Status } from './shared/status';
import { UsePasskey } from './shared/UsePasskey';

type Open =
  { what: 'add' } | { what: 'use'; passkey: MadePasskey } | { what: 'remove'; passkey: Passkey };

interface PasskeySecurityProps {
  status: Status;
  /** What the parts below have done. */
  earlier: Status;
  onSessionChanged: () => void;
  /** Another session took the place of this one, with another end. */
  onSessionRenewed: () => void;
  /** Whether the old way may have ended although no answer came. */
  onUnsure: (unsure: boolean) => void;
  /** The parts for a password, a code and a computer, which only the old way needs. */
  children: ReactNode;
}

/** The account security of the Super Admin, with passkeys. */
export function PasskeySecurity(props: PasskeySecurityProps) {
  const { status, earlier, onSessionChanged, onSessionRenewed, onUnsure, children } = props;
  const { t } = useTranslation();
  const [all, setAll] = useState<Passkeys>();
  const [failed, setFailed] = useState(false);
  const [tries, setTries] = useState(0);
  const [open, setOpen] = useState<Open>();
  const [step, setStep] = useState<string>('name');
  const [news, setNews] = useState(earlier);

  useEffect(() => {
    const closed = new AbortController();
    async function load() {
      const signal = AbortSignal.any([closed.signal, AbortSignal.timeout(20_000)]);
      const answer = await listPasskeys(signal).catch(() => 'problem' as const);
      if (closed.signal.aborted) {
        return;
      }
      if (answer === 'session-changed') {
        onSessionChanged();
      } else if (answer === 'problem') {
        setFailed(true);
      } else {
        setAll(answer);
      }
    }
    void load();
    return () => {
      closed.abort();
    };
  }, [tries, onSessionChanged]);

  /** The server says what is true now. Until then nothing is shown that may have changed. */
  function loadAgain() {
    setAll(undefined);
    setFailed(false);
    setTries((before) => before + 1);
  }
  function backToList(text?: string, statusKind: Status['statusKind'] = 'neutral') {
    setOpen(undefined);
    setStep('name');
    setNews(text ? { status: text, statusKind } : {});
    loadAgain();
  }
  function endWith(reason: string) {
    if (reason === 'session-changed') {
      onSessionChanged();
    } else if (reason === 'list-changed') {
      backToList(t('passkeys.listChanged'), 'problem');
    } else {
      // Another tab, or an earlier try without an answer, went further. The list says how far.
      backToList(t('passkeys.lookAgain'), 'problem');
    }
  }

  const onBack = () => {
    backToList();
  };
  if (open && all) {
    const { complete } = all;
    switch (open.what) {
      case 'add':
        return (
          <Page key="add" title={t('passkeys.addTitle')} step={step} {...status}>
            <MakePasskey
              where="session"
              proof={complete ? 'passkey' : 'password'}
              onStep={setStep}
              onMade={(passkey) => {
                setOpen({ what: 'use', passkey });
              }}
              onEnd={endWith}
              onBack={onBack}
            />
          </Page>
        );
      case 'use': {
        const endsOldWay =
          !complete && all.passkeys.some((one) => one.lastUsedAt && one.id !== open.passkey.id);
        return (
          <Page key="use" title={t('passkeys.useTitle')} {...status}>
            <UsePasskey
              where="session"
              passkey={open.passkey}
              endsOldWay={endsOldWay}
              {...(endsOldWay && { onUnsure })}
              onUsed={() => {
                onSessionRenewed();
                backToList(t(endsOldWay ? 'passkeys.oldWayEnded' : 'passkeys.used'));
              }}
              onEnd={endWith}
              onBack={onBack}
            />
          </Page>
        );
      }
      case 'remove': {
        const { passkey } = open;
        return (
          <Page key="remove" title={t('passkeys.removeTitle')} {...status}>
            <RemovePasskey
              passkey={passkey}
              complete={complete}
              onRemoved={() => {
                if (passkey.ofThisSession) {
                  onSessionChanged();
                } else {
                  backToList(t('passkeys.removed'));
                }
              }}
              onListChanged={() => {
                endWith('list-changed');
              }}
              onSessionChanged={onSessionChanged}
              onBack={onBack}
            />
          </Page>
        );
      }
    }
  }
  return (
    <Page key="security" title={t('security.title')} {...(status.status ? status : news)}>
      {all ? (
        <>
          <PasskeyList
            all={all}
            onAdd={() => {
              setOpen({ what: 'add' });
            }}
            onUse={(passkey) => {
              setOpen({ what: 'use', passkey });
            }}
            onRemove={(passkey) => {
              setOpen({ what: 'remove', passkey });
            }}
          />
          {!all.complete && (
            <>
              <hr className="border-line" />
              {children}
            </>
          )}
        </>
      ) : (
        <>
          <p aria-live="polite">{!failed && t('passkeys.loading')}</p>
          <Problem text={failed ? t('passkeys.loadFailed') : undefined} />
          {failed && <MainButton label={t('practices.again')} onClick={loadAgain} />}
        </>
      )}
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </Page>
  );
}
