import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { OldPracticeCall } from '../../api/oldPracticeCalls';
import { MainButton } from '../../shared/MainButton';
import { groupPhone } from '../../shared/phone';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { ListingLink } from '../../shared/ListingLink';

interface CallQuestionProps {
  call: OldPracticeCall;
  /** One below the heading that it stands under. */
  level: 2 | 3;
  /** For a caller without a name. */
  somebody: string;
  /** Says why nothing was decided, when the same answer can be given again. */
  decide: (listed: boolean) => Promise<string | undefined>;
  /** What else can be done, until one of the answers is chosen. */
  children?: ReactNode;
}

/** For the second person. Both answers are final, so each says first what it does. */
export function CallQuestion({ call, level, somebody, decide, children }: CallQuestionProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const [answer, setAnswer] = useState<boolean>();
  /** Its button is there again, and gets the focus back. */
  const [kept, setKept] = useState<boolean>();
  const [problem, setProblem] = useState<string>();
  const [busy, setBusy] = useState(false);
  const effect = useRef<HTMLParagraphElement>(null);
  useLayoutEffect(() => {
    if (answer !== undefined) {
      effect.current?.focus();
    }
  }, [answer]);
  const phone = groupPhone(call.phone);
  const { oldPractice, possibleDuplicate } = call;
  // In each heading and button, because several of these can be on one page.
  const place = t('call.place', { name: oldPractice.name, suburb: oldPractice.suburb });
  const Heading = level === 2 ? 'h2' : 'h3';
  const choose = (listed: boolean) => {
    setAnswer(listed);
    setKept(undefined);
  };

  async function send(listed: boolean) {
    setBusy(true);
    setProblem(undefined);
    const why = await decide(listed);
    setBusy(false);
    setProblem(why);
  }

  return (
    <section className="grid gap-3 rounded-xl border border-line px-4 py-3 wrap-anywhere">
      <Heading className="font-bold">
        {t(possibleDuplicate ? 'call.questionDuplicate' : 'call.question', { place, phone })}
      </Heading>
      <p>
        {t('call.questionAbout', {
          by: call.calledBy ?? somebody,
          phone,
          moment: momentText(call.calledAt),
          address: call.email,
        })}
      </p>
      <p>{t(possibleDuplicate ? 'call.onlyDrop' : 'call.questionHelp')}</p>
      <ListingLink address={call.listing} text="call.openPage" />
      {oldPractice.listing !== call.listing && (
        <ListingLink address={oldPractice.listing} text="call.openAddedPage" />
      )}
      {answer === undefined ? (
        <>
          {!possibleDuplicate && (
            <TextButton
              label={t('call.listed', { phone, place })}
              startsWithFocus={kept === true}
              onClick={() => {
                choose(true);
              }}
            />
          )}
          <TextButton
            label={t(possibleDuplicate ? 'call.drop' : 'call.notListed', { place })}
            startsWithFocus={kept === false}
            onClick={() => {
              choose(false);
            }}
          />
          {children}
        </>
      ) : (
        <>
          <p ref={effect} tabIndex={-1} className="font-semibold">
            {t(answer ? 'call.listedEffect' : 'call.notListedEffect', { address: call.email })}
          </p>
          <Problem takesFocus text={problem} />
          <MainButton
            label={t(busy ? 'call.saving' : answer ? 'call.listedNow' : 'call.notListedNow', {
              place,
            })}
            busy={busy}
            onClick={() => void send(answer)}
          />
          <TextButton
            label={t('call.keep', { place })}
            busy={busy}
            onClick={() => {
              setKept(answer);
              setAnswer(undefined);
              setProblem(undefined);
            }}
          />
        </>
      )}
    </section>
  );
}
