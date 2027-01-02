import { useContext } from 'react';
import { useTranslation } from 'react-i18next';
import type { PracticeChecks } from '../../api/practiceChecks';
import { groupAbn } from '../../shared/abn';
import { isProblem } from '../../shared/emailStates';
import { groupPhone } from '../../shared/phone';
import { dateOf, TimeZone } from '../../shared/times';

const PARTS = ['NAME', 'ABN', 'PHONE', 'REPLY_INBOX'] as const;
type Details = PracticeChecks['details'];

const LOOKS = {
  NOT_CHECKED: 'bg-needbg text-need',
  READY: 'bg-needbg text-need',
  CHECKED: 'bg-okbg text-ok',
};

const shown = ({ name, abn, phone, replyInbox }: Details) => ({
  NAME: name,
  ABN: groupAbn(abn),
  PHONE: phone && groupPhone(phone),
  REPLY_INBOX: replyInbox,
});

/** The details that every check is about, and how they differ from the ones checked last. */
export function DetailsNow({ now }: { now: PracticeChecks }) {
  const { t, i18n } = useTranslation();
  const timeZone = useContext(TimeZone);
  const { lastChecked, missing } = now;
  const values = shown(now.details);
  const checked = lastChecked && shown(lastChecked.details);
  const list = new Intl.ListFormat(i18n.language).format(
    missing.map((part) => t(`checks.missingPart.${part}`)),
  );
  return (
    <section className="grid gap-3">
      <p
        className={`justify-self-start rounded-lg px-2 py-1 text-sm font-semibold ${LOOKS[now.check]}`}
      >
        {t(`practices.check.${now.check}`)}
      </p>
      {lastChecked && (
        <div className="grid gap-2 rounded-xl bg-needbg px-4 py-3 text-need">
          <p>
            {t(lastChecked.changed.length > 0 ? 'checks.changed' : 'checks.changedBack', {
              date: dateOf(lastChecked.checkedAt, i18n.language, timeZone),
            })}
          </p>
          {isProblem(lastChecked.emailState) && lastChecked.emailState && (
            <p>
              {t('checks.emailProblem', {
                state: t(`people.emailState.${lastChecked.emailState}`),
              })}
            </p>
          )}
        </div>
      )}
      {missing.length > 0 && now.check !== 'CHECKED' && (
        <p>{t(now.checks.length > 0 ? 'checks.missingForRest' : 'checks.missing', { list })}</p>
      )}
      {now.nameMixesAlphabets && (
        <p className="rounded-xl bg-needbg px-4 py-3 text-need">{t('checks.mixedAlphabets')}</p>
      )}
      <h2 className="font-bold">{t('checks.details')}</h2>
      <dl className="grid gap-2">
        {PARTS.map((part) => (
          <div key={part}>
            <dt className="text-sm text-soft">{t(`checks.part.${part}`)}</dt>
            <dd className="font-semibold wrap-anywhere">
              {values[part] ?? t('checks.none')}
              {lastChecked?.changed.includes(part) && (
                <span className="block text-sm font-normal text-need">
                  {t('checks.before', { value: checked?.[part] })}
                </span>
              )}
            </dd>
          </div>
        ))}
      </dl>
    </section>
  );
}
