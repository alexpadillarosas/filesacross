import type { SyntheticEvent } from 'react';
import { useTranslation } from 'react-i18next';
import type { SignerForm } from '../../api/forms';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { TextField } from '../../shared/TextField';
import { WordsOfForm } from '../../shared/WordsOfForm';
import { useFirstWrong } from '../../shared/useFirstWrong';
import type { Visit } from './visit';

/** Somebody who helps the Patient. What was typed stays when the box isn't ticked. */
export interface Help {
  ticked: boolean;
  name: string;
}

interface ReadFormProps {
  visit: Visit;
  says: SignerForm;
  /** Only for the Patient. */
  help: Help | undefined;
  /** Whether the form says already who helps. */
  isHelpShown: boolean;
  /** Whether that name was put on it only now. */
  isHelpNew: boolean;
  /** Whether that is why the form is shown again. */
  isNews: boolean;
  status: string | undefined;
  onHelp: (help: Help) => void;
  onNext: () => void;
  /** Only for whoever signs for the Patient. */
  onOther: () => void;
  onWrong: () => void;
}

/** All of the form, in the words that the server signs. Nothing here may add to them. */
export function ReadForm(props: ReadFormProps) {
  const { visit, says, help, isHelpShown, isHelpNew, isNews, status } = props;
  const { onHelp, onNext, onOther, onWrong } = props;
  const { t } = useTranslation();
  const { busy, changes, device, problem, wrongSigner } = visit;
  const place = useFirstWrong(wrongSigner);
  const wrongHelper = wrongSigner.find((one) => one.startsWith('HELPER_'));
  const mustShow = help?.ticked === true && !isHelpShown;
  const send = (event: SyntheticEvent) => {
    event.preventDefault();
    if (!busy) {
      onNext();
    }
  };
  return (
    <Page title={t('read.title')} status={status} startsAtNotice={isNews}>
      <Notice text={changes > 0 ? t('read.changed') : undefined} time={changes} takesFocus />
      <Notice text={isHelpNew ? t('read.helperShown') : undefined} takesFocus />
      <WordsOfForm says={says} />
      <form ref={place} onSubmit={send} noValidate className="grid gap-5">
        {help && (
          <>
            <label className="flex cursor-pointer items-center gap-3">
              <input
                type="checkbox"
                checked={help.ticked}
                disabled={busy}
                onChange={(event) => {
                  onHelp({ ...help, ticked: event.target.checked });
                }}
                className="size-5 shrink-0 accent-act"
              />
              {t('read.helped')}
            </label>
            {help.ticked && (
              <TextField
                label={t('read.helper')}
                value={help.name}
                onChange={(name) => {
                  onHelp({ ...help, name });
                }}
                readOnly={busy}
                problem={wrongHelper && t(`who.wrong.${wrongHelper}`)}
              />
            )}
          </>
        )}
        <p>{t(`read.unwilling.${device}`)}</p>
        <Notice text={problem && t('who.not-sent')} />
        <MainButton
          label={t(busy ? 'who.busy' : mustShow ? 'read.showHelper' : 'read.next')}
          busy={busy}
        />
      </form>
      {!help && <TextButton label={t('read.other')} onClick={onOther} />}
      <TextButton label={t('read.wrong')} busy={busy} onClick={onWrong} />
    </Page>
  );
}
