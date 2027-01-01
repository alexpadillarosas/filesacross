import { useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { ChosenReminder } from '../../api/reminders';
import { Page } from '../../layout/Page';
import { MainButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { TextField } from '../../shared/TextField';
import { weekdayOf } from './day';
import type { LinkStore, LinkView } from './store';
import { momentOf } from './time';

interface ReminderPageProps {
  reminder: ChosenReminder;
  view: LinkView;
  store: LinkStore;
  status: string | undefined;
  /** To the Request, with nothing chosen. */
  onBack: () => void;
}

/** The visitor chooses the day of one reminder. Whatever is uploading goes on meanwhile. */
export function ReminderPage({ reminder, view, store, status, onBack }: ReminderPageProps) {
  const { t } = useTranslation();
  const [day, setDay] = useState('');
  const { busy, reminded } = view;
  const form = useRef<HTMLFormElement>(null);
  // Each refusal is a new one, so this happens again after the same mistake.
  useLayoutEffect(() => {
    if (reminded?.is === 'wrong') {
      form.current?.querySelector('input')?.focus();
    }
  }, [reminded]);
  const days = (of: { first: string; last: string }) => ({
    first: weekdayOf(of.first),
    last: weekdayOf(of.last),
  });
  const problem =
    reminded?.is === 'limit'
      ? t('link.remind.limit', { time: momentOf(reminded.nextAt) })
      : reminded?.is === 'not-sent' || reminded?.is === 'too-busy'
        ? t(`link.remind.${reminded.is}`)
        : undefined;
  return (
    <Page title={t('link.remind.title')} status={status}>
      <form
        ref={form}
        noValidate
        className="grid gap-5"
        onSubmit={(event) => {
          event.preventDefault();
          if (!busy) {
            store.remindMe(day);
          }
        }}
      >
        <p>{t('link.remind.text')}</p>
        <TextField
          label={t('link.remind.day')}
          help={t('link.remind.dayHelp', days(reminder))}
          value={day}
          readOnly={busy}
          onChange={setDay}
          problem={
            reminded?.is === 'wrong'
              ? t(`link.remind.wrong.${reminded.day.why}`, days(reminded.day))
              : undefined
          }
        />
        <Notice takesFocus text={problem} />
        <MainButton label={t(busy ? 'link.remind.busy' : 'link.remind.confirm')} busy={busy} />
      </form>
      <TextButton label={t('link.answer.back')} busy={busy} onClick={onBack} />
    </Page>
  );
}
