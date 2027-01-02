import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { unlockLink, type UnlockResult } from '../../api/sendings';
import { News } from '../../shared/News';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { ifTooLate, useWhenItCloses } from './round';
import type { Reload } from './WhoSigned';

interface LinkLockProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: OpenedRequest;
  /** The server knows something newer than this page. */
  onChanged: () => void;
  reload: Reload;
  onSessionChanged: () => void;
}

type Refusal = Exclude<UnlockResult, 'done' | 'session-changed'> | 'failed';

/** After these, the same button can be pressed again. */
const CAN_REPEAT: readonly Refusal[] = ['failed', 'temporarily-unavailable'];

/** That the link of the Old Practice is locked, and the way to unlock it. */
export function LinkLock(props: LinkLockProps) {
  const { practice, email, request, onChanged, reload, onSessionChanged } = props;
  const { t } = useTranslation();
  const momentText = useMomentText();
  const [busy, setBusy] = useState(false);
  const [refusal, setRefusal] = useState<Refusal>();
  /** The lock that this person undid. A later one is another lock. */
  const [unlocked, setUnlocked] = useState<string>();
  // The server sends null when it isn't locked.
  const lockedAt = request.sent?.lockedAt ?? undefined;
  const isLocked = lockedAt !== undefined && lockedAt !== unlocked;
  const isDone = unlocked !== undefined && !isLocked;

  useWhenItCloses(request, () => {
    setUnlocked(undefined);
    setRefusal(ifTooLate);
  });

  async function unlock(shown: string) {
    setBusy(true);
    setRefusal(undefined);
    const answer = await unlockLink(practice, request.id, email, shown).catch(
      () => 'failed' as const,
    );
    setBusy(false);
    if (answer === 'done') {
      setUnlocked(shown);
      onChanged();
    } else if (answer === 'session-changed') {
      setRefusal('failed');
      onSessionChanged();
    } else {
      setRefusal(answer);
      if (!CAN_REPEAT.includes(answer)) {
        onChanged();
      }
    }
  }

  if (!isLocked && !isDone && !refusal) {
    return null;
  }
  return (
    <section className="grid justify-items-start gap-3">
      <News takesFocus text={isDone ? t('linkLock.done') : undefined} />
      {isLocked && (
        <>
          <h2 className="text-lg font-bold">{t('linkLock.title')}</h2>
          <p className="rounded-xl bg-needbg px-4 py-3 text-need">
            {t('linkLock.text', {
              moment: momentText(lockedAt),
              phone: groupPhone(request.oldPractice.phone),
            })}
          </p>
        </>
      )}
      <Problem takesFocus text={refusal && t(`linkLock.refused.${refusal}`)} />
      {(isDone || refusal) && reload === 'failed' && (
        <>
          <Problem text={t('linkLock.notLoaded')} />
          <TextButton label={t('linkLock.again')} onClick={onChanged} />
        </>
      )}
      {isLocked && (
        <TextButton
          label={t(busy ? 'linkLock.busy' : 'linkLock.unlock')}
          busy={busy}
          onClick={() => void unlock(lockedAt)}
        />
      )}
    </section>
  );
}
