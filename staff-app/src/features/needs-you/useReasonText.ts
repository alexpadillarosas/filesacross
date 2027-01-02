import { useTranslation } from 'react-i18next';
import type { Need, TaskReason } from '../../api/needsYou';
import { longDate } from '../../shared/dates';

/** These are no calls to an Old Practice. Any other reason doesn't compile without its script. */
type WithoutScript =
  | 'TELL_PATIENT'
  | 'FORM_RETURNED'
  | 'FORM_ADDRESS'
  | 'FORM_LOCKED'
  | 'FORM_UNSIGNED'
  | 'FORM_OVER'
  | 'TO_SEND'
  | 'FILE_OF_ANOTHER'
  | 'FILE_OF_SEVERAL'
  | 'ROUND_WAITS'
  | 'RECORD_ARRIVED'
  | 'FILE_BLOCKED'
  | 'LINK_ENDS'
  | 'SECOND_CALL'
  | 'DECIDE_CHANGE';
/** These are about an entry of the Directory, and so never on the page of a Request. */
type OfAddress = 'SECOND_CALL' | 'DECIDE_CHANGE';
/** What helps is that the Old Practice sends files again. */
type WithNewLink = 'RECORD_BLOCKED' | 'NOT_COLLECTED' | 'FILE_BLOCKED';
type WithScript = Exclude<TaskReason, WithoutScript>;

/** The words for each reason. None of them has a name or a number in it, and none is ever a code. */
export function useReasonText() {
  const { t, i18n } = useTranslation();
  /** Why it waits. */
  const why = ({ reason, day, message }: Need): string => {
    if (message && i18n.exists(`needsYou.message.${message}`)) {
      return t(`needsYou.message.${message}`);
    }
    return i18n.exists(`needsYou.reason.${reason}`)
      ? t(`needsYou.reason.${reason}`, { day: day && longDate(day, i18n.language) })
      : t('needsYou.reason.unknown');
  };
  /** What helps. Only with a new link can an Old Practice send anything after its files came. */
  const help = ({ reason }: Need, canAskForMore: boolean): string | undefined =>
    canAskForMore && i18n.exists(`needsYou.helpAsking.${reason}`)
      ? t(`needsYou.helpAsking.${reason as WithNewLink}`)
      : i18n.exists(`needsYou.help.${reason}`)
        ? t(`needsYou.help.${reason as Exclude<TaskReason, OfAddress>}`)
        : undefined;
  /** What to say on the phone to an Old Practice. It has the Reference, and never whom it is about. */
  const script = ({ reason }: Need, practice: string, reference: string): string | undefined =>
    i18n.exists(`needsYou.script.${reason}`)
      ? t('needsYou.say', {
          practice,
          words: t(`needsYou.script.${reason as WithScript}`, { reference }),
        })
      : undefined;
  /** What to say to a Patient or Signer. It names no Old Practice, no reason and no Reference. */
  const tell = (
    { message }: Need,
    practice: string,
    reader: 'PATIENT' | 'SIGNER' | 'EXPECTED_SIGNER',
    isFirst: boolean,
  ): string | undefined => {
    const words = `needsYou.tell.${message ?? ''}.${reader}`;
    if (!i18n.exists(words)) {
      return undefined;
    }
    const said = t(words as 'needsYou.tell.PROBLEM.PATIENT');
    // Whoever phones says only once who it is.
    return isFirst
      ? t('needsYou.say', { practice, words: said })
      : t('needsYou.sayMore', { words: said });
  };
  return { why, help, script, tell };
}
