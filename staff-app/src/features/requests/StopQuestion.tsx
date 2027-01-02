import { useContext, useLayoutEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import type { CloseChoice, Ending, WrongClosing } from '../../api/requestStops';
import type { OpenedRequest } from '../../api/requests';
import { Choice } from '../../shared/Choice';
import { MainButton } from '../../shared/MainButton';
import { Problem } from '../../shared/Problem';
import { TextArea } from '../../shared/TextArea';
import { TextButton } from '../../shared/TextButton';
import { PersonTold } from './PersonTold';
import { EffectsAfterSending, SentOthers, wasSent } from './StopSent';
import { useUndoText } from './useUndoText';
import { WithoutNames } from './withoutNames';

const CHOICES: readonly CloseChoice[] = [
  'NOT_NEEDED',
  'ENTERED_TWICE',
  'WRONG_DETAILS',
  'NOT_REACHED',
  'NOT_BELIEVED',
  'OTHER',
];

interface StopQuestionProps {
  kind: Ending['kind'];
  request: OpenedRequest;
  /** Why it is closed. Empty when nothing is chosen. */
  choice: CloseChoice | '';
  /** Only for another reason. */
  note: string;
  wrong: WrongClosing | undefined;
  problem: string | undefined;
  busy: boolean;
  onChoice: (choice: CloseChoice | '') => void;
  onNote: (note: string) => void;
  onEnd: () => void;
  onKeep: () => void;
}

/** What happens, and whether it can be undone, before anything happens. */
export function StopQuestion(props: StopQuestionProps) {
  const { kind, request, choice, note, wrong, problem, busy } = props;
  const { onChoice, onNote, onEnd, onKeep } = props;
  const { t } = useTranslation();
  const isNotBelieved = kind === 'close' && choice === 'NOT_BELIEVED';
  /** Opening it again brings back everything but the check of the Patient. */
  const saysCheck = isNotBelieved && Boolean(request.stop?.reopening.to);
  const others = request.stop?.others ?? 0;
  const areHidden = useContext(WithoutNames) !== undefined;
  const { patient, reference, oldPractice } = request;
  const title = useRef<HTMLHeadingElement>(null);
  useLayoutEffect(() => {
    title.current?.focus();
  }, []);
  return (
    <form
      noValidate
      className="grid w-full gap-3"
      onSubmit={(event) => {
        event.preventDefault();
        if (!busy) {
          onEnd();
        }
      }}
    >
      <h2 ref={title} tabIndex={-1} className="text-lg font-bold">
        {t(`stop.${kind}Title`)}
      </h2>
      <p className="font-semibold wrap-anywhere">
        {areHidden
          ? t('stop.whichHidden', { name: oldPractice.name, reference })
          : t('stop.which', { patient, name: oldPractice.name, reference })}
      </p>
      <p>{t(`stop.${kind}Help`)}</p>
      <Effects kind={kind} request={request} isNotBelieved={isNotBelieved} />
      {kind === 'close' && (
        <>
          <Choice
            label={t('stop.reason')}
            value={choice}
            options={CHOICES.map((value) => ({ value, label: t(`stop.choice.${value}`) }))}
            none={t('stop.choose')}
            onChange={(value) => {
              if (!busy) {
                onChoice(value);
              }
            }}
            problem={wrong === 'CHOICE_MISSING' ? t('stop.wrong.CHOICE_MISSING') : undefined}
          />
          <p aria-live="polite" className={saysCheck ? 'font-semibold' : 'sr-only'}>
            {saysCheck && t('stop.undoNotBelieved')}
          </p>
          <p
            aria-live="polite"
            className={isNotBelieved && others > 0 ? 'font-semibold' : 'sr-only'}
          >
            {isNotBelieved && others > 0 && t('stop.othersNotBelieved', { count: others })}
          </p>
          {choice === 'OTHER' && (
            <TextArea
              label={t('stop.note')}
              help={t('stop.noteHelp')}
              value={note}
              hidden={areHidden ? t('stop.noteHidden') : undefined}
              readOnly={busy}
              startsWithFocus={false}
              onChange={(value) => {
                if (!busy) {
                  onNote(value);
                }
              }}
              problem={wrong && wrong !== 'CHOICE_MISSING' ? t(`stop.wrong.${wrong}`) : undefined}
            />
          )}
        </>
      )}
      <SentOthers others={request.sentOthers} />
      <Problem takesFocus text={problem} />
      <div className="justify-self-start">
        <MainButton label={t(busy ? 'stop.busy' : `stop.${kind}Now`)} busy={busy} />
      </div>
      <TextButton label={t('stop.keep')} busy={busy} onClick={onKeep} />
    </form>
  );
}

interface EffectsProps {
  kind: Ending['kind'];
  request: OpenedRequest;
  /** Then the others don't go on unchanged, which stands below the reason. */
  isNotBelieved: boolean;
}

function Effects({ kind, request, isNotBelieved }: EffectsProps) {
  const { t } = useTranslation();
  const undoText = useUndoText();
  const { stop, status } = request;
  if (!stop) {
    return null;
  }
  const { others, keptDays } = stop;
  const isWaiting = status === 'WAITING_FOR_SIGNATURE';
  // The Old Practice of one that was sent had a link, which the end has stopped or stops.
  const undo =
    kind === 'close'
      ? undoText(stop.reopening, Boolean(request.sent))
      : t(isWaiting ? 'stop.noUndo' : 'stop.noUndoSigned');
  return (
    <>
      <p className="font-semibold">{undo}</p>
      {/* One that was sent, ended and opened again can have an Old Practice that nobody has told. */}
      {(wasSent(request) || stop.telling !== 'NOBODY') && (
        <EffectsAfterSending request={request} telling={stop.telling} />
      )}
      <PersonTold
        told={kind === 'close' ? stop.onClosing : stop.onWithdrawal}
        about={kind === 'close' ? 'PROBLEM' : 'WITHDRAWN'}
      />
      <p>
        {isWaiting
          ? t('stop.deleted', { count: keptDays })
          : t(status === 'BEING_CHECKED' ? 'stop.staysChecked' : 'stop.stays')}
      </p>
      {others > 0 && !isNotBelieved && <p>{t('stop.others', { count: others })}</p>}
      {isWaiting && <p>{t(others > 0 ? 'stop.formChanges' : 'stop.formCloses')}</p>}
    </>
  );
}
