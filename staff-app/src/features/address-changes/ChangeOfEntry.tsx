import { useTranslation } from 'react-i18next';
import {
  decideChange,
  takeBackChange,
  type AddressChange,
  type ChangeRefusal,
} from '../../api/addressChanges';
import type { OldPracticeOverview } from '../../api/oldPracticeCalls';
import { ChangeCard, type Step } from './ChangeCard';

/** After these, the same button can be pressed again. */
const CAN_REPEAT: readonly ChangeRefusal[] = [
  'temporarily-unavailable',
  'practice-not-checked',
  'practice-suspended',
  'product-off',
  'entry-email-stopped',
  'entry-own-email',
];

interface ChangeOfEntryProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  change: AddressChange;
  onlyFilesAcross: boolean;
  onDecided: (now: OldPracticeOverview) => void;
  /** The server knows something newer. */
  onOutdated: (why: ChangeRefusal) => void;
  onSessionChanged: () => void;
}

/** The last proposal of the own practice for an Old Practice, and what this person can do. */
export function ChangeOfEntry(props: ChangeOfEntryProps) {
  const { practice, email, change, onlyFilesAcross } = props;
  const { onDecided, onOutdated, onSessionChanged } = props;
  const { t } = useTranslation();
  const isWaiting = change.state === 'WAITING';
  const steps: Step[] = change.own
    ? isWaiting || change.state === 'WAITS_FOR_SUPER_ADMIN'
      ? ['takeBack']
      : []
    : isWaiting && !onlyFilesAcross
      ? ['approve', 'reject']
      : [];

  async function act(step: Step) {
    const result = await (
      step === 'takeBack'
        ? takeBackChange(practice, change.id, email)
        : decideChange(practice, change.id, step === 'approve', email)
    ).catch(() => 'failed' as const);
    if (typeof result === 'object') {
      onDecided(result);
      return undefined;
    }
    if (result === 'session-changed') {
      onSessionChanged();
      return t('change.refused.failed');
    }
    if (result === 'failed' || CAN_REPEAT.includes(result)) {
      return t(`change.refused.${result}`);
    }
    onOutdated(result);
    return undefined;
  }

  return (
    <ChangeCard
      key={change.id}
      change={change}
      level={2}
      somebody={t('call.somebody')}
      steps={steps}
      act={act}
    >
      {steps.includes('approve') && <p>{t('change.mayCheck')}</p>}
      <p className="text-sm text-soft">{t('change.onlyYou')}</p>
    </ChangeCard>
  );
}
