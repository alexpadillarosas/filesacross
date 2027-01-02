import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { wantToHear } from '../../../api/releases';
import { ChoiceButton } from '../../../shared/Buttons';
import { Notice } from '../../../shared/Notice';

interface InvitationProps {
  link: string;
  address: string;
  /** The question is gone, and the keyboard was in it. */
  onDone: () => void;
}

/**
 * Whether somebody wants to hear of FilesAcross. Both answers weigh the same and nothing is chosen
 * before. A "no" goes nowhere. It stands alone, so that it can go without touching anything else.
 */
export function Invitation({ link, address, onDone }: InvitationProps) {
  const { t } = useTranslation();
  const [is, setIs] = useState<'asked' | 'coming' | 'failed' | 'yes' | 'no' | 'gone'>('asked');
  if (is === 'no') {
    return null;
  }
  if (is === 'yes') {
    return <Notice takesFocus text={t('upload.invitation.thanks')} />;
  }
  if (is === 'gone') {
    return <Notice takesFocus text={t('upload.invitation.gone')} />;
  }
  const sayYes = async () => {
    setIs('coming');
    setIs(
      await wantToHear(link).then(
        (isKept) => (isKept ? ('yes' as const) : ('gone' as const)),
        () => 'failed' as const,
      ),
    );
  };
  return (
    <section aria-label={t('upload.invitation.ask')} className="grid gap-3">
      <p className="font-semibold">{t('upload.invitation.ask')}</p>
      <p>
        <bdi>{address}</bdi>
      </p>
      <Notice text={is === 'failed' ? t('upload.invitation.failed') : undefined} />
      <div className="grid gap-3 sm:grid-cols-2">
        <ChoiceButton
          label={t('upload.invitation.yes')}
          busy={is === 'coming'}
          onClick={() => void sayYes()}
        />
        <ChoiceButton
          label={t('upload.invitation.no')}
          busy={is === 'coming'}
          onClick={() => {
            setIs('no');
            onDone();
          }}
        />
      </div>
    </section>
  );
}
