import { useTranslation } from 'react-i18next';
import { Problem } from '../../shared/Problem';
import { TextButton } from '../../shared/TextButton';
import type { useParts } from './useParts';

interface PartsEndProps {
  of: Pick<ReturnType<typeof useParts>, 'hasMore' | 'problem' | 'busy' | 'more'> & {
    rows: unknown[] | undefined;
  };
  /** On the button for the next part. */
  label: string;
}

/** Below a list that comes in parts: a button for the next one, and what went wrong. */
export function PartsEnd({ of, label }: PartsEndProps) {
  const { t } = useTranslation();
  const { rows, hasMore, problem, busy, more } = of;
  const isLoading = busy || (!rows && !problem);
  return (
    <>
      <p aria-live="polite" className={rows && 'sr-only'}>
        {isLoading ? t('requests.loading') : undefined}
      </p>
      <Problem text={problem && !busy ? t(`requests.${problem}`) : undefined} />
      {(hasMore || problem === 'failed') && (
        <TextButton label={problem ? t('directory.again') : label} busy={busy} onClick={more} />
      )}
    </>
  );
}
