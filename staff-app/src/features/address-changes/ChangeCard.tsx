import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { AddressChange } from '../../api/addressChanges';
import { Detail } from '../../shared/Detail';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { ListingLink } from '../../shared/ListingLink';
import { TwoAddresses } from './TwoAddresses';

/** What somebody can do with a proposal. */
export type Step = 'approve' | 'reject' | 'takeBack' | 'reverse';

interface ChangeCardProps {
  change: AddressChange;
  /** One below the heading that it stands under. */
  level: 2 | 3;
  /** For people without a name. */
  somebody: string;
  steps: readonly Step[];
  /** Says why nothing was changed, when the same can be pressed again. */
  act: (step: Step) => Promise<string | undefined>;
  isShared?: boolean;
  /** Other details about it. */
  details?: ReactNode;
  children?: ReactNode;
}

/** One proposal with both addresses. Every step is final, so each says first what it does. */
export function ChangeCard(props: ChangeCardProps) {
  const { change, level, somebody, steps, act, isShared = false, details, children } = props;
  const { t } = useTranslation();
  const momentText = useMomentText();
  const [step, setStep] = useState<Step>();
  /** Its button is there again, and gets the focus back. */
  const [kept, setKept] = useState<Step>();
  const [problem, setProblem] = useState<string>();
  const [busy, setBusy] = useState(false);
  const effect = useRef<HTMLParagraphElement>(null);
  useLayoutEffect(() => {
    if (step) {
      effect.current?.focus();
    }
  }, [step]);
  const { oldPractice, state, secondBy, decidedBySuperAdmin, endedAt } = change;
  // In each heading and button, because several of these can be on one page.
  const place = t('call.place', { name: oldPractice.name, suburb: oldPractice.suburb });
  const Heading = level === 2 ? 'h2' : 'h3';
  const isWaiting = state === 'WAITING' || state === 'WAITS_FOR_SUPER_ADMIN';
  // Whoever rejects is the second person too, unless somebody had approved it for the practice before.
  const rejectedBy =
    state === 'REJECTED' && (decidedBySuperAdmin ? t('call.filesAcross') : (secondBy ?? somebody));
  const approvedBy = rejectedBy
    ? decidedBySuperAdmin && secondBy
    : (secondBy ?? (decidedBySuperAdmin && !isWaiting && t('call.filesAcross')));

  async function send(chosen: Step) {
    setBusy(true);
    setProblem(undefined);
    const why = await act(chosen);
    setBusy(false);
    setProblem(why);
    if (why === undefined) {
      // The same proposal can stay on the page, and nothing is left to confirm.
      setStep(undefined);
    }
  }

  return (
    <section className="grid gap-3 rounded-xl border border-line px-4 py-3 wrap-anywhere">
      <Heading className="font-bold">
        {step === 'reverse'
          ? t('change.reverseQuestion', { place })
          : t(isWaiting ? 'change.waitingTitle' : 'change.of', { place })}
      </Heading>
      <dl className="grid gap-2">
        <TwoAddresses
          oldEmail={change.oldEmail}
          newEmail={change.newEmail}
          isShared={isShared && isWaiting}
        />
        <Detail label={t('call.phoneCalled')}>{groupPhone(change.phone)}</Detail>
        <Detail label={t('call.listingFound')}>
          <ListingLink address={change.listing} text="call.openListing" />
        </Detail>
        <Detail label={t('change.proposedBy')}>
          {t('call.practices.at', {
            by: change.own ? t('call.you') : (change.proposedBy ?? somebody),
            moment: momentText(change.proposedAt),
          })}
        </Detail>
        {approvedBy && <Detail label={t('change.secondPerson')}>{approvedBy}</Detail>}
        {rejectedBy && <Detail label={t('change.rejectedBy')}>{rejectedBy}</Detail>}
        <Detail label={t('change.stateIs')}>{t(`change.state.${state}`)}</Detail>
        <Detail label={t(isWaiting ? 'change.decideBy' : 'change.endedAt')}>
          {momentText(isWaiting ? change.decideBy : (endedAt ?? change.decideBy))}
        </Detail>
        {details}
      </dl>
      {isWaiting && steps.includes('approve') && <p>{t('change.approveHelp')}</p>}
      {isWaiting && change.possibleDuplicate && <p>{t('change.duplicate')}</p>}
      {step === undefined ? (
        <>
          {steps
            .filter((one) => one !== 'approve' || !change.possibleDuplicate)
            .map((one) => (
              <TextButton
                key={one}
                label={t(`change.do.${one}`, { place })}
                startsWithFocus={kept === one}
                onClick={() => {
                  setStep(one);
                  setKept(undefined);
                }}
              />
            ))}
          {children}
        </>
      ) : (
        <>
          <p ref={effect} tabIndex={-1} className="font-semibold">
            {t(`change.effect.${step}`, { before: change.oldEmail, after: change.newEmail })}
          </p>
          <Problem takesFocus text={problem} />
          <MainButton
            label={t(busy ? 'call.saving' : `change.now.${step}`, { place })}
            busy={busy}
            onClick={() => void send(step)}
          />
          <TextButton
            label={t('change.keep', { place })}
            busy={busy}
            onClick={() => {
              setKept(step);
              setStep(undefined);
              setProblem(undefined);
            }}
          />
        </>
      )}
    </section>
  );
}
