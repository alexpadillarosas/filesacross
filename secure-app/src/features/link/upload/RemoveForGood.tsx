import { useTranslation } from 'react-i18next';
import { MainButton, TextButton } from '../../../shared/Buttons';
import { Question } from './Question';

interface RemoveForGoodProps {
  /** Of the file. */
  name: string;
  /** Whether nothing is left to send without it. */
  isLast: boolean;
  onRemove: () => void;
  onClose: () => void;
}

/** After the time of the Request, nothing can take the place of a file that is removed. */
export function RemoveForGood({ name, isLast, onRemove, onClose }: RemoveForGoodProps) {
  const { t } = useTranslation();
  return (
    <Question
      title={t('upload.removeForGood.title')}
      text={t(isLast ? 'upload.removeForGood.last' : 'upload.removeForGood.text', { file: name })}
      onClose={onClose}
    >
      <MainButton label={t('upload.removeForGood.keep')} onClick={onClose} />
      <TextButton label={t('upload.removeForGood.yes')} onClick={onRemove} />
    </Question>
  );
}
