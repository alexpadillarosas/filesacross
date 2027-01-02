import { useId, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { PublicForm } from '../../api/publicForms';
import type { OpenPage } from '../../api/publicPages';
import { TextButton } from '../../shared/Buttons';
import { Lines } from '../../shared/Lines';
import { WordsOfForm } from '../../shared/WordsOfForm';
import { isEmpty, type Step } from './form';
import { StepPage } from './StepPage';
import type { Form } from './useForm';

interface WholeFormProps {
  form: Form;
  page: OpenPage;
  says: PublicForm;
}

/**
 * What the form means, what was typed, and then every word of it, as the server made it. After it
 * the email address is confirmed, and then the form can be signed.
 */
export function WholeForm({ form, page, says }: WholeFormProps) {
  const { t } = useTranslation();
  const { typed, signing } = form.state;
  const { changed } = signing;
  const whom = typed.whom ?? 'me';
  const { name: practice, phone } = page;
  const { name } = says;
  const label = (one: Parameters<typeof labelKey>[0]) => t(labelKey(one));
  const given = (one: Parameters<typeof labelKey>[0], value: string) =>
    isEmpty(value) ? [] : [{ label: label(one), value: value.trim() }];
  /** Chosen from the list, but the form has only its words. */
  const isUnclear = (place: number) =>
    typed.practices[place]?.state !== undefined && says.takenAs[place] === 'TYPED';
  return (
    <StepPage
      form={form}
      title={t('form.whole.title')}
      news={changed && t('form.whole.changed')}
      onNext={() => {
        form.next();
      }}
    >
      {changed && <Texts title={t('form.whole.new')} texts={changed.added} />}
      {changed && <Texts title={t('form.whole.gone')} texts={changed.gone} />}
      <Part title={t('form.whole.facts')}>
        <ul className="grid list-disc gap-2 pl-6">
          <li>{t(`form.whole.learn.${whom}`, { name, practice })}</li>
          {says.isUnder18 && <li>{t('form.whole.child', { name })}</li>}
          <li>{t('form.whole.see')}</li>
          <li>{t('form.whole.filesAcross')}</li>
          <li>{t('form.whole.fee')}</li>
          <li>{t('form.whole.money')}</li>
          <li>{t('form.whole.withdraw', { practice, phone })}</li>
        </ul>
      </Part>
      <Part title={t('form.whole.details')}>
        <Group form={form} step="whom" title={t('form.whole.whom')}>
          <Lines lines={[{ label: label('whom'), value: t(`form.whole.${whom}`) }]} />
        </Group>
        <Group form={form} step="person" title={t(`form.whole.person.${whom}`)}>
          <Lines
            lines={[
              ...given('name', typed.name),
              { label: label('dateOfBirth'), value: says.born },
              ...given('previousName', typed.previousName),
            ]}
          />
        </Group>
        <Group form={form} step="contact" title={t('form.whole.contact')}>
          <Lines
            lines={
              whom === 'me'
                ? [...given('email', typed.email), ...given('phone', typed.phone)]
                : [
                    ...given('theirEmail', typed.theirEmail),
                    ...given('theirPhone', typed.theirPhone),
                    ...given('signer', typed.signer),
                    ...given('email', typed.email),
                    ...given('phone', typed.phone),
                    ...given(
                      'authority',
                      typed.authority === 'OTHER'
                        ? typed.words
                        : typed.authority
                          ? t(`who.${typed.authority}`)
                          : '',
                    ),
                  ]
            }
          />
        </Group>
        <Group form={form} step="practices" title={t('form.whole.practices')}>
          <Lines
            lines={typed.practices.map((one, place) => ({
              label: t('form.whole.labels.practice', { number: place + 1 }),
              value: !one.state
                ? t('form.practices.asTyped', { ...one })
                : isUnclear(place)
                  ? t('form.practices.asUnclear', { ...one })
                  : t('form.practices.asListed', { ...one }),
            }))}
          />
          {typed.practices
            .filter((_, place) => isUnclear(place))
            .map(({ name: old }, line) => (
              <p key={line}>{t('form.whole.unclear', { old, practice })}</p>
            ))}
        </Group>
        {whom === 'me' && (
          <Group form={form} step="helper" title={t('form.whole.helper')}>
            <Lines
              lines={[
                {
                  label: label('helper'),
                  value: typed.isHelped ? typed.helper.trim() : t('form.whole.labels.nobody'),
                },
              ]}
            />
          </Group>
        )}
      </Part>
      <Part title={t('form.whole.text')}>
        <div className="grid gap-5 rounded-xl border border-soft p-4">
          <WordsOfForm says={says} />
        </div>
      </Part>
    </StepPage>
  );
}

const labelKey = <
  K extends
    | 'whom'
    | 'name'
    | 'dateOfBirth'
    | 'previousName'
    | 'email'
    | 'phone'
    | 'theirEmail'
    | 'theirPhone'
    | 'signer'
    | 'authority'
    | 'helper',
>(
  one: K,
) => `form.whole.labels.${one}` as const;

function Part({ title, children }: { title: string; children: ReactNode }) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="grid gap-4">
      <h2 id={id} className="text-xl font-bold">
        {title}
      </h2>
      {children}
    </section>
  );
}

/** What changed in the form, when something did. */
const Texts = ({ title, texts }: { title: string; texts: readonly string[] }) =>
  texts.length > 0 && (
    <Part title={title}>
      <ul className="grid list-disc gap-2 pl-6">
        {texts.map((text, place) => (
          <li key={place}>{text}</li>
        ))}
      </ul>
    </Part>
  );

/** What belongs to one step, with the way back to it. */
function Group(props: { form: Form; step: Step; title: string; children: ReactNode }) {
  const { form, step, title, children } = props;
  const { t } = useTranslation();
  return (
    <div className="grid gap-2 border-t border-line pt-4">
      <h3 className="font-bold">{title}</h3>
      {children}
      <TextButton
        label={t('form.whole.correct')}
        about={title}
        onClick={() => {
          form.correct(step);
        }}
      />
    </div>
  );
}
