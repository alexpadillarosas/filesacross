import { useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { NamedPractice, WrongInForm } from '../../api/publicForms';
import type { OpenPage } from '../../api/publicPages';
import { ChoiceButton, TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { TextField } from '../../shared/TextField';
import { draftOf, draftOfWrong, isEmpty, isThere, NO_DRAFT, type Draft } from './form';
import { OldPracticeSearch } from './OldPracticeSearch';
import { StepPage } from './StepPage';
import type { Form } from './useForm';
import { useWrong } from './useWrong';

interface OldPracticesStepProps {
  form: Form;
  page: OpenPage;
  isStillOpen: () => Promise<boolean>;
}

/** What takes the focus once it is on the page. Another one each time, also for the same place. */
interface Target {
  is: 'another' | 'field';
}

/** Who is asked for the records: chosen from the list, or typed when it isn't there. */
export function OldPracticesStep({ form, page, isStillOpen }: OldPracticesStepProps) {
  const { t } = useTranslation();
  const { typed, wrong, isBusy } = form.state;
  const { practices, draft } = typed;
  const problem = useWrong(wrong);
  /** Whether another one is being added. The first one needs no button for that. */
  const [isAdding, setIsAdding] = useState(
    practices.length === 0 || draft.at === 'type' || !isEmpty(draft.text),
  );
  const [news, setNews] = useState('');
  /** What is the matter with what was chosen or typed just now. */
  const [mistake, setMistake] = useState<'twice' | 'notChosen' | 'notAdded' | 'notSaved'>();
  const [target, setTarget] = useState<Target>();
  const fields = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (target) {
      // Without the button, there is no room for another one, and the next step follows.
      const find = (what: string) => fields.current?.querySelector<HTMLElement>(what);
      const place =
        (target.is === 'another'
          ? find('[data-another] button')
          : (find('input[aria-invalid="true"]') ?? find('input'))) ?? fields.current;
      place?.focus();
    }
  }, [target]);

  const isCorrecting = draft.place !== undefined;
  const isFull = practices.length >= page.mostOldPractices && !isCorrecting;
  const isOpen = isAdding || practices.length === 0 || isCorrecting;

  const set = (next: Draft) => {
    setMistake(undefined);
    form.type({ draft: next });
  };

  /** What the server said about the others stays, and the next of them is corrected then. */
  const goOn = (all: readonly NamedPractice[], left: readonly WrongInForm[], said: string) => {
    const next = draftOfWrong(all, left);
    form.type({ practices: all, draft: next ?? NO_DRAFT });
    form.refuse([...left]);
    setMistake(undefined);
    setNews(said);
    setIsAdding(all.length === 0);
    setTarget({ is: next || all.length === 0 ? 'field' : 'another' });
  };
  const without = (place: number | undefined) =>
    wrong.filter((one) => one.place !== undefined && one.place !== place);

  const add = (one: NamedPractice, place?: number) => {
    if (isThere(practices, one, place)) {
      setMistake('twice');
      setTarget({ is: 'field' });
    } else if (place === undefined) {
      goOn([...practices, one], without(place), t('form.practices.added', { name: one.name }));
    } else {
      goOn(
        practices.map((other, at) => (at === place ? one : other)),
        without(place),
        t('form.practices.saved', { name: one.name }),
      );
    }
  };

  const remove = (place: number, name: string) => {
    goOn(
      practices.filter((_, at) => at !== place),
      // Those after it move up. Whether one is still there twice is asked again with the form.
      without(place)
        .filter(({ fault }) => fault !== 'TWICE')
        .map((one) =>
          one.place !== undefined && one.place > place ? { ...one, place: one.place - 1 } : one,
        ),
      t('form.practices.removed', { name }),
    );
  };

  const typeDraft = (part: Partial<Draft>) => {
    const next = { ...draft, ...part };
    if (next.place !== undefined && isEmpty(next.name + next.suburb)) {
      // Whatever is typed now is another practice, and takes the place of none.
      form.refuse(without(next.place));
      setIsAdding(true);
      set({ ...NO_DRAFT, at: 'type' });
      if (practices.length >= page.mostOldPractices) {
        // There is no room for another one, so the fields are gone.
        setTarget({ is: 'field' });
      }
    } else {
      set(next);
    }
  };

  const missing = (['name', 'suburb'] as const)
    .filter((one) => isEmpty(draft[one]))
    .map((one) => ({
      field: one === 'name' ? ('OLD_PRACTICE_NAME' as const) : ('OLD_PRACTICE_SUBURB' as const),
      fault: 'MISSING' as const,
      ...at(draft.place),
    }));
  const sayMissing = () => {
    setMistake(undefined);
    form.refuse([...without(draft.place), ...missing]);
  };

  const addTyped = () => {
    if (missing.length > 0) {
      sayMissing();
    } else {
      add({ name: draft.name.trim(), suburb: draft.suburb.trim() }, draft.place);
    }
  };

  const next = () => {
    const isTyping = isOpen && draft.at === 'type' && !isEmpty(draft.name + draft.suburb);
    const before = draft.place === undefined ? undefined : practices[draft.place];
    const isSame = before?.name === draft.name && before.suburb === draft.suburb;
    if (isTyping && !isSame && missing.length > 0) {
      sayMissing();
    } else if (isTyping && !isSame) {
      setMistake(isCorrecting ? 'notSaved' : 'notAdded');
      setTarget({ is: 'field' });
    } else if (isOpen && draft.at === 'search' && !isEmpty(draft.text)) {
      setMistake('notChosen');
      setTarget({ is: 'field' });
    } else {
      setMistake(undefined);
      form.next(isSame ? { draft: NO_DRAFT } : {});
    }
  };

  /** What is wrong with one that isn't in the fields at the moment. */
  const elsewhere = (place: number) =>
    place === draft.place
      ? undefined
      : (problem('OLD_PRACTICE_NAME', place) ?? problem('OLD_PRACTICE_SUBURB', place));
  const noneYet = practices.length === 0 ? problem('OLD_PRACTICES') : undefined;
  const said = mistake && t(`form.wrong.${mistake}`);
  return (
    <StepPage form={form} title={t(`form.practices.title.${typed.whom ?? 'me'}`)} onNext={next}>
      <p>{t('form.practices.help')}</p>
      <p role="status" className="sr-only">
        {news}
      </p>
      <Notice text={practices.length > 0 ? problem('OLD_PRACTICES') : undefined} />
      {practices.length > 0 && (
        <section aria-label={t('form.practices.chosen')} className="grid gap-3">
          <h2 className="text-xl font-bold">{t('form.practices.chosen')}</h2>
          <ul className="grid gap-3">
            {practices.map((one, place) => (
              <li key={place} className="grid gap-1 rounded-xl border border-soft px-4 py-3">
                <bdi>
                  {one.state
                    ? t('form.practices.asListed', { ...one })
                    : t('form.practices.asTyped', { ...one })}
                </bdi>
                <Notice text={problem('OLD_PRACTICE', place) ?? elsewhere(place)} />
                <div className="flex flex-wrap gap-x-6">
                  {(!one.state || elsewhere(place) !== undefined) && (
                    <TextButton
                      label={t('form.practices.correct')}
                      about={one.name}
                      busy={isBusy}
                      onClick={() => {
                        set(draftOf(one, place));
                        setTarget({ is: 'field' });
                      }}
                    />
                  )}
                  <TextButton
                    label={t('form.practices.remove')}
                    about={one.name}
                    busy={isBusy}
                    onClick={() => {
                      remove(place, one.name);
                    }}
                  />
                </div>
              </li>
            ))}
          </ul>
        </section>
      )}
      <div ref={fields} tabIndex={-1} className="grid gap-5 outline-none">
        {isFull ? (
          <p>{t('form.practices.most', { count: page.mostOldPractices, practice: page.name })}</p>
        ) : !isOpen ? (
          <div data-another="">
            <ChoiceButton
              label={t('form.practices.another')}
              busy={isBusy}
              onClick={() => {
                setNews('');
                setIsAdding(true);
                setTarget({ is: 'field' });
              }}
            />
          </div>
        ) : draft.at === 'search' ? (
          <OldPracticeSearch
            page={page.page}
            text={draft.text}
            readOnly={isBusy}
            problem={said ?? noneYet}
            isStillOpen={isStillOpen}
            onType={(text) => {
              set({ ...draft, text });
            }}
            onChoose={add}
            onNotListed={() => {
              set({ ...draft, at: 'type', name: draft.text.trim() });
              setTarget({ is: 'field' });
            }}
          />
        ) : (
          <>
            <p>{t('form.practices.typedHelp')}</p>
            <TextField
              label={t('form.practices.name')}
              value={draft.name}
              onChange={(name) => {
                typeDraft({ name });
              }}
              readOnly={isBusy}
              problem={said ?? problem('OLD_PRACTICE_NAME', draft.place) ?? noneYet}
            />
            <TextField
              label={t('form.practices.suburb')}
              value={draft.suburb}
              onChange={(suburb) => {
                typeDraft({ suburb });
              }}
              readOnly={isBusy}
              problem={problem('OLD_PRACTICE_SUBURB', draft.place)}
            />
            <ChoiceButton
              label={t(isCorrecting ? 'form.practices.save' : 'form.practices.add')}
              busy={isBusy}
              onClick={addTyped}
            />
            {isCorrecting ? (
              <TextButton
                label={t('form.practices.cancel')}
                busy={isBusy}
                onClick={() => {
                  goOn(practices, without(draft.place), '');
                }}
              />
            ) : (
              <TextButton
                label={t('form.practices.toSearch')}
                onClick={() => {
                  set(NO_DRAFT);
                  form.refuse([]);
                  setTarget({ is: 'field' });
                }}
              />
            )}
          </>
        )}
      </div>
    </StepPage>
  );
}

const at = (place: number | undefined) => (place === undefined ? {} : { place });
