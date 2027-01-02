import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import type { ReceivedFile } from '../../api/recordDownloads';
import type { OpenedRequest } from '../../api/requests';
import { isolated } from '../../shared/isolated';
import { Problem } from '../../shared/Problem';
import { sizeOf } from '../../shared/size';
import { TextButton } from '../../shared/TextButton';
import { useLimitText } from '../../shared/useLimitText';
import { useMomentText } from '../../shared/useMomentText';
import { isPending, type Downloads } from './useDownloads';

const NEED = 'rounded-xl bg-needbg px-4 py-3 text-need';

interface OneFileProps {
  file: ReceivedFile;
  round: number;
  request: OpenedRequest;
  downloads: Downloads;
  /** When a question about it follows. */
  isHeading?: boolean;
}

/** What the page knows of one received file, and the way to get it. */
export function OneFile({ file, round, request, downloads, isHeading }: OneFileProps) {
  const { t, i18n } = useTranslation();
  const momentText = useMomentText();
  const limitText = useLimitText('record.limit');
  const check = useId();
  const Name = isHeading ? 'h3' : 'p';
  const { id, name, size, number, savedAs, compared, blocked, firstDownloadedAt } = file;
  const state = downloads.stateOf(id);
  const hint = `record.hint.${compared ?? ''}`;
  const problem =
    state?.is === 'limit'
      ? limitText(state)
      : state?.is === 'failed'
        ? t(`record.refused.${state.why}`)
        : undefined;
  return (
    <>
      <Name>
        <bdi className="font-semibold">{name}</bdi> ({sizeOf(size, i18n.language)})
      </Name>
      <p className="text-soft">
        {round > 1 ? t('record.laterNumber', { number, round }) : t('record.number', { number })}
      </p>
      {blocked ? (
        <p className={NEED}>
          {t('record.blocked')} {firstDownloadedAt && t('record.blockedLate')}
        </p>
      ) : (
        i18n.exists(hint) && (
          <p className={compared === 'MATCHED' ? undefined : NEED}>
            {t(hint as 'record.hint.NOT_FOUND', {
              patient: isolated(request.patient),
              practice: isolated(request.oldPractice.name),
            })}
          </p>
        )
      )}
      <p className="text-soft">
        {firstDownloadedAt
          ? t('record.downloaded', { moment: momentText(firstDownloadedAt) })
          : t('record.notYet')}
      </p>
      {!blocked && (
        <>
          <p className="text-soft">{t('record.savedAs', { name: savedAs })}</p>
          <p id={check}>{t('record.check')}</p>
          <TextButton
            label={t('record.download')}
            spoken={t('record.downloadFile', { file: isolated(name) })}
            busy={isPending(state)}
            describedBy={check}
            onClick={() => {
              downloads.download(id);
            }}
          />
          <p aria-live={state?.byAll ? 'off' : 'polite'}>
            {state?.is === 'started' && t('record.started', { name: savedAs })}
            {state?.is === 'waiting' && t('record.waiting')}
          </p>
          {state?.byAll && problem ? (
            // What is said at the end counts them.
            <p className={NEED}>{problem}</p>
          ) : (
            <Problem text={problem} />
          )}
        </>
      )}
    </>
  );
}
