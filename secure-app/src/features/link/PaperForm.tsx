import { useTranslation } from 'react-i18next';
import type { SentPaperForm, SentRequest } from '../../api/sentRequest';
import { MainButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { Picture } from '../../shared/Picture';
import type { LinkStore, LinkView } from './store';
import { momentOf } from './time';

interface PaperFormProps {
  request: SentRequest;
  paper: SentPaperForm;
  view: LinkView;
  store: LinkStore;
}

/**
 * The scan of a form on paper. Somebody asks for it first, because each time is recorded. A picture
 * is drawn here, and a PDF is only ever saved.
 */
export function PaperForm({ request, paper, view, store }: PaperFormProps) {
  const { t } = useTranslation();
  const { copy, picture } = view;
  const isComing = copy?.is === 'coming';
  const problem =
    copy === undefined || isComing || copy.is === 'given'
      ? undefined
      : t(`link.paper.${copy.is}`, {
          time: copy.is === 'limit' ? momentOf(copy.nextAt) : undefined,
        });
  return (
    <>
      {paper.sameAs && (
        <p>{t('link.request.namedAs', { name: paper.oldPractice, now: paper.sameAs })}</p>
      )}
      {picture && <Picture content={picture} label={t('link.paper.picture')} />}
      {picture && <p>{t('link.paper.cannotSee', request.practice)}</p>}
      <MainButton
        label={t(
          isComing
            ? 'link.paper.coming'
            : picture
              ? 'link.paper.save'
              : paper.kind === 'PDF'
                ? 'link.paper.savePdf'
                : 'link.paper.show',
        )}
        busy={isComing}
        onClick={picture ? store.savePicture : store.download}
      />
      <p aria-live="polite">{copy?.is === 'given' && t('link.paper.given')}</p>
      <Notice text={problem} />
    </>
  );
}
