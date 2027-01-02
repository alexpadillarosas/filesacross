import { useTranslation } from 'react-i18next';
import type { OpenedRequest } from '../../api/requests';
import { isolated } from '../../shared/isolated';
import { groupPhone } from '../../shared/phone';
import { useMomentText } from '../../shared/useMomentText';
import { AddingNews, AddingOver } from './Adding';
import { Incomplete } from './Incomplete';
import { useEndedText } from './useEndedText';
import { useRefusedText } from './useRefusedText';

type Told = NonNullable<OpenedRequest['notAccepted']>['told'];

const TAKEN_BACK = ['NOT_THEIRS', 'CANCELLED'] as const;
/** What a file was refused for when it was about the wrong people. */
const ABOUT_PEOPLE = ['OTHER_PERSON', 'SEVERAL_PEOPLE'] as const;

/**
 * What the practice must know of files: that they are checked, that it has them and what is missing,
 * that none was accepted, that they were deleted or taken back, or that this Request may be wrong. Also
 * how it ended with them: somebody confirmed them, or nobody did in time.
 * Never a name of one, because nobody has confirmed yet that they are for this practice.
 */
export function FilesPart(props: {
  request: OpenedRequest;
  /** The files themselves stand on the page, with what is missing. */
  isRecordShown: boolean;
}) {
  const { request, isRecordShown } = props;
  const { t } = useTranslation();
  const momentText = useMomentText();
  const refusedText = useRefusedText();
  const endedText = useEndedText();
  const received = isRecordShown ? undefined : request.received;
  const { checked, notAccepted, deleted, refusedToo, perhapsWrong, oldPractice } = request;
  const { confirmed, status, since, adding } = request;
  /** A question about what was added is for the Old Practice, and stands here in any case. */
  const isChecked = Boolean(checked && (!adding || checked.questions > 0));
  const isNotCollected = status === 'NOT_COLLECTED';
  const [last] = request.ended;
  // The page shows them where the files are, as long as there are any.
  const ended = isRecordShown || isNotCollected ? [] : request.ended;
  // A later server can know another way, and then there is nothing to say.
  const takenBack = TAKEN_BACK.find((one) => one === request.takenBack);
  if (
    !isChecked &&
    !received &&
    !notAccepted &&
    !deleted &&
    !takenBack &&
    !confirmed &&
    !isNotCollected &&
    ended.length === 0 &&
    perhapsWrong.length === 0
  ) {
    return null;
  }
  /** They were added to what the practice has, so this isn't about all files. */
  const isAdded = status === 'RECEIVED';
  const practice = isolated(oldPractice.name);
  const toldText = (told: Told) =>
    t(`files.told.${told}`, { phone: groupPhone(oldPractice.phone) });
  return (
    <section className="grid justify-items-start gap-3">
      <h2 className="text-lg font-bold">{t('files.title')}</h2>
      {checked && isChecked && (
        <>
          {/* What is added to files that the practice has is named with them. */}
          {!adding && <p>{t('files.checked', { moment: momentText(checked.sentAt) })}</p>}
          {checked.questions > 0 && (
            <p>
              {t('files.question', { count: checked.questions })}{' '}
              {checked.told && toldText(checked.told)}
            </p>
          )}
        </>
      )}
      {received && (
        <p>{t('files.received', { count: received.files, moment: momentText(received.at) })}</p>
      )}
      {received && <Incomplete leftOut={received.leftOut} />}
      {!isRecordShown && <AddingNews request={request} />}
      {confirmed && (
        <p>
          {t(confirmed.by === undefined ? 'files.confirmed' : 'files.confirmedBy', {
            person: isolated(confirmed.by ?? ''),
            moment: momentText(confirmed.at),
          })}
        </p>
      )}
      {isNotCollected && (
        <p>
          {t(
            last && last.blocked === last.files
              ? 'files.notCollectedBlocked'
              : 'files.notCollected',
            {
              moment: momentText(since),
              practice: isolated(oldPractice.name),
              phone: groupPhone(oldPractice.phone),
            },
          )}
          {last &&
            last.blocked > 0 &&
            last.blocked < last.files &&
            ` ${t('files.blockedOfThem', { count: last.blocked })}`}
        </p>
      )}
      {ended.map((one) => (
        <p key={one.round}>{endedText(one)}</p>
      ))}
      {takenBack && (
        <p>
          {isAdded
            ? t(`adding.takenBack.${takenBack}`, { practice })
            : t(`files.takenBack.${takenBack}`)}
          {refusedToo.length > 0 &&
            ` ${t('files.refusedToo', { reasons: refusedText(refusedToo) })}`}
        </p>
      )}
      {perhapsWrong.length > 0 && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">
          {ABOUT_PEOPLE.map((why) => ({ why, one: perhapsWrong.find((some) => some.why === why) }))
            .flatMap(({ why, one }) =>
              one ? [t(`files.perhapsWrong.${why}`, { count: one.count })] : [],
            )
            .join(' ')}{' '}
          {t('files.perhapsWrong.compare')}
        </p>
      )}
      {notAccepted && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t(isAdded ? 'adding.notAccepted' : 'files.notAccepted', {
            count: notAccepted.reasons.reduce((sum, { count }) => sum + count, 0),
            reasons: refusedText(notAccepted.reasons),
            practice,
          })}{' '}
          {toldText(notAccepted.told)}
        </p>
      )}
      {deleted && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">
          {t(
            `${isAdded ? 'adding' : 'files'}.deleted.${deleted.why === 'NO_ANSWER' ? 'NO_ANSWER' : 'NOT_CHECKED'}`,
            { practice },
          )}{' '}
          {toldText(deleted.told)}
        </p>
      )}
      {isAdded && (takenBack ?? notAccepted ?? deleted) && <AddingOver request={request} />}
    </section>
  );
}
