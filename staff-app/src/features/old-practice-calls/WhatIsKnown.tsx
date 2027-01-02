import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { OldPractice } from '../../api/directory';
import { decideCall, type OldPracticeOverview, type CallRefusal } from '../../api/oldPracticeCalls';
import { TextButton } from '../../shared/TextButton';
import { NoNewRequests, useNewRequestsStopped } from '../../shared/NoNewRequests';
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
  /** To propose another address in place of the confirmed one. */
  onStartChange: () => void;
  onDecided: (now: OldPracticeOverview) => void;
  /** The server knows something newer. */
  onOutdated: (why: CallRefusal) => void;
  /** To see the entry to use instead. */
  onOther: (entry: OldPractice) => void;
  onSessionChanged: () => void;
  /** The proposal, if this practice made one. */
  children?: ReactNode;
}

/** What the own practice did about the address of an Old Practice, and what somebody can do now. */
export function WhatIsKnown(props: WhatIsKnownProps) {
  const { practice, email, overview, onStart, onDecided, onOutdated, onSessionChanged } = props;
  const { t } = useTranslation();
  const { onStartChange, onOther, children } = props;
  const isOff = useNewRequestsStopped();
  const { address, changeProposed, missingChecks, onlyFilesAcross, call, staying } = overview;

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
  const notChecked = missingChecks.length > 0 && (
    <p>
      {t('call.notChecked', {
        list: missingChecks.map((one) => t(`call.missingCheck.${one}`)).join(', '),
      })}
    </p>
  );
  const start =
    address === 'REJECTED' ? (
      <p>{t('call.REJECTED')}</p>
    ) : staying ? (
      <>
        <p>{t('call.MERGED', { place: t('directory.place', staying) })}</p>
        <TextButton
          label={t('call.openStaying', { place: t('directory.place', staying) })}
          onClick={() => {
            onOther(staying);
          }}
        />
      </>
    ) : address === 'POSSIBLE_DUPLICATE' ? (
      <p>{t('call.possibleDuplicate')}</p>
    ) : changeProposed ? (
      <p>{t(address === 'STOPPED' ? 'change.proposedStopped' : 'change.proposed')}</p>
    ) : address === 'STOPPED' || address === 'CONFIRMED' ? (
      <>
        {address === 'STOPPED' && <p>{t('call.stopped')}</p>}
        {address === 'STOPPED' && notChecked}
        {address === 'STOPPED' && !notChecked && (
          // Open Requests go on, also when no new ones are allowed, and they wait for this.
          <TextButton
            label={t(isWaiting ? 'call.startAgain' : 'call.startStopped')}
            onClick={onStart}
          />
        )}
        {isOff && <NoNewRequests />}
        {!isOff && !notChecked && <TextButton label={t('change.start')} onClick={onStartChange} />}
      </>
    ) : isOff ? (
      <NoNewRequests />
    ) : (
      notChecked || (
        <>
          {isWaiting && <p className="text-sm text-soft">{t('call.startAgainHelp')}</p>}
          <TextButton label={t(isWaiting ? 'call.startAgain' : 'call.start')} onClick={onStart} />
        </>
      )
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
      {children}
    </>
  );
}
