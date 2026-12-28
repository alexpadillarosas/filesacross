import { useTranslation } from 'react-i18next';
import { decideCall, type OldPracticeOverview, type CallRefusal } from '../../api/oldPracticeCalls';
import { TextButton } from '../../shared/TextButton';
import { CallFacts } from './CallFacts';
import { CallQuestion } from './CallQuestion';

/** After these, the same answer can be given again. */
const CAN_REPEAT: readonly CallRefusal[] = [
  'temporarily-unavailable',
  'practice-not-checked',
  'practice-suspended',
  'product-off',
];

interface WhatIsKnownProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  overview: OldPracticeOverview;
  /** To record a call. */
  onStart: () => void;
  onDecided: (now: OldPracticeOverview) => void;
  /** The server knows something newer. */
  onOutdated: (why: CallRefusal) => void;
  onSessionChanged: () => void;
}

/** What the own practice did about the address of an Old Practice, and what somebody can do now. */
export function WhatIsKnown(props: WhatIsKnownProps) {
  const { practice, email, overview, onStart, onDecided, onOutdated, onSessionChanged } = props;
  const { t } = useTranslation();
  const { address, missingChecks, onlyFilesAcross, call } = overview;

  async function decide(id: string, listed: boolean) {
    const result = await decideCall(practice, id, listed, email).catch(() => 'failed' as const);
    if (typeof result === 'object') {
      onDecided(result);
      return undefined;
    }
    if (result === 'session-changed') {
      onSessionChanged();
      return t('call.refused.failed');
    }
    if (result === 'failed' || CAN_REPEAT.includes(result)) {
      return t(`call.refused.${result}`);
    }
    onOutdated(result);
    return undefined;
  }

  const isWaiting = call?.state === 'WAITING';
  const start =
    address === 'POSSIBLE_DUPLICATE' ? (
      <p>{t('call.possibleDuplicate')}</p>
    ) : address === 'STOPPED' ? (
      <p>{t('call.stopped')}</p>
    ) : address === 'CONFIRMED' ? null : missingChecks.length > 0 ? (
      <p>
        {t('call.notChecked', {
          list: missingChecks.map((one) => t(`call.missingCheck.${one}`)).join(', '),
        })}
      </p>
    ) : (
      <>
        {isWaiting && <p className="text-sm text-soft">{t('call.startAgainHelp')}</p>}
        <TextButton label={t(isWaiting ? 'call.startAgain' : 'call.start')} onClick={onStart} />
      </>
    );
  if (call && isWaiting && !call.own && !onlyFilesAcross) {
    return (
      <CallQuestion
        key={call.id}
        call={call}
        level={2}
        somebody={t('call.somebody')}
        decide={(listed) => decide(call.id, listed)}
      >
        {start}
      </CallQuestion>
    );
  }
  return (
    <>
      {call && <CallFacts call={call} onlyFilesAcross={onlyFilesAcross} />}
      {start}
    </>
  );
}
