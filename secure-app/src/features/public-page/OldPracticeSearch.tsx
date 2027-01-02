import { useEffect, useId, useRef, useState, type KeyboardEvent } from 'react';
import { useTranslation } from 'react-i18next';
import { TooManyCalls } from '../../api/calls';
import {
  searchOldPractices,
  type FoundPractices,
  type PublicOldPractice,
} from '../../api/publicForms';
import { TextButton } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { hasLongWord } from './form';

/** In milliseconds after the last letter, so that not every letter is a search. */
const WAIT = 400;
/** After this, somebody could think that nothing happens. */
const LONG = 1000;
/** So many signs, and still no word of three letters. */
const MANY_SIGNS = 3;

interface OldPracticeSearchProps {
  /** The secret of this visit. */
  page: string;
  text: string;
  readOnly: boolean;
  problem: string | undefined;
  isStillOpen: () => Promise<boolean>;
  onType: (text: string) => void;
  onChoose: (one: PublicOldPractice) => void;
  /** Somebody types it instead. */
  onNotListed: () => void;
}

type Answer = FoundPractices | 'limit' | 'failed' | { wait: number };

/**
 * A text field with a list under it. The list stands in the page and covers nothing, so it can be
 * read at any size of the letters. Its last line leads to those who aren't in it.
 */
export function OldPracticeSearch(props: OldPracticeSearchProps) {
  const { page, text, readOnly, problem, isStillOpen, onType, onChoose, onNotListed } = props;
  const { t } = useTranslation();
  const id = useId();
  /** It belongs to these letters, and is never shown under other ones. */
  const [answer, setAnswer] = useState<{ to: string; is: Answer }>();
  /** The search that runs for longer than a moment. */
  const [slow, setSlow] = useState<string>();
  /** Which line of the list the keyboard is at. The last one is for what isn't in it. */
  const [active, setActive] = useState<number>();
  const [isClosed, setIsClosed] = useState(false);
  /** Goes up when somebody tries again. */
  const [round, setRound] = useState(0);
  const searched = text.trim();
  const isLongEnough = hasLongWord(searched);
  const question = `${String(round)} ${searched}`;
  // The newest one, without another search because of it.
  const open = useRef(isStillOpen);
  useEffect(() => {
    open.current = isStillOpen;
  });

  useEffect(() => {
    if (!hasLongWord(searched)) {
      return;
    }
    // Whatever comes back for other letters is for nobody any more.
    const stop = new AbortController();
    const search = async (): Promise<Answer> => {
      const ask = () => searchOldPractices(page, searched, stop.signal);
      let found = await ask();
      if (found === 'not-available' && !stop.signal.aborted && (await open.current())) {
        found = await ask();
      }
      return found === 'not-available' ? 'failed' : found;
    };
    const wait = setTimeout(() => {
      void search()
        .catch((e: unknown) =>
          e instanceof TooManyCalls ? { wait: Math.ceil(e.wait / 60_000) } : ('failed' as const),
        )
        .then((found) => {
          if (!stop.signal.aborted) {
            setAnswer({ to: question, is: found });
            setActive(undefined);
            setIsClosed(false);
          }
        });
    }, WAIT);
    const moment = setTimeout(() => {
      setSlow(question);
    }, WAIT + LONG);
    return () => {
      clearTimeout(wait);
      clearTimeout(moment);
      stop.abort();
    };
  }, [page, searched, question]);

  const idOf = (line: number) => `${id}-line-${String(line)}`;
  const activeId = active === undefined ? undefined : idOf(active);
  useEffect(() => {
    if (activeId !== undefined) {
      // The browser does this only for what has the keyboard itself, and that is the field.
      document.getElementById(activeId)?.scrollIntoView({ block: 'nearest' });
    }
  }, [activeId]);

  const shown = isLongEnough && answer?.to === question ? answer.is : undefined;
  const all = typeof shown === 'object' && 'oldPractices' in shown ? shown : undefined;
  const found = all?.oldPractices;
  const isOpen = found !== undefined && !isClosed && !readOnly;

  const choose = (line: number) => {
    const one = found?.[line];
    if (one) {
      onChoose(one);
    } else {
      onNotListed();
    }
  };

  const onKeyDown = (event: KeyboardEvent) => {
    // Enter and the arrows can belong to a letter that is only half typed.
    if (!found || readOnly || event.nativeEvent.isComposing) {
      return;
    }
    const last = found.length;
    switch (event.key) {
      case 'ArrowDown':
        setActive(!isOpen || active === undefined || active === last ? 0 : active + 1);
        break;
      case 'ArrowUp':
        setActive(!isOpen || !active ? last : active - 1);
        break;
      case 'Enter':
        if (!isOpen || active === undefined) {
          return;
        }
        choose(active);
        break;
      case 'Escape':
        if (!isOpen) {
          return;
        }
        setActive(undefined);
        setIsClosed(true);
        event.preventDefault();
        return;
      default:
        return;
    }
    setIsClosed(false);
    event.preventDefault();
  };

  const isTooShort = !isLongEnough && searched.length >= MANY_SIGNS;
  const isSlow = isLongEnough && shown === undefined && slow === question;
  const status = isTooShort
    ? t('form.practices.tooShort')
    : isSlow
      ? t('form.practices.searching')
      : all &&
        (all.oldPractices.length === 0
          ? t('form.practices.foundNone')
          : t(all.hasMore ? 'form.practices.foundMore' : 'form.practices.found', {
              count: all.oldPractices.length,
            }));
  // Only those who hear the page must be told what everybody else sees.
  const isSeen = isTooShort || isSlow || found?.length === 0 || all?.hasMore === true;
  const notFound =
    shown === 'limit' || shown === 'failed'
      ? t(`form.practices.${shown}`)
      : shown && 'wait' in shown
        ? t('form.practices.too-busy', { count: shown.wait })
        : undefined;

  return (
    <div className="grid gap-2">
      <label htmlFor={id} className="font-semibold">
        {t('form.practices.search')}
      </label>
      <p id={`${id}-help`}>{t('form.practices.searchHelp')}</p>
      <input
        id={id}
        type="text"
        role="combobox"
        aria-autocomplete="list"
        aria-expanded={isOpen}
        aria-controls={isOpen ? `${id}-list` : undefined}
        aria-activedescendant={isOpen && active !== undefined ? idOf(active) : undefined}
        aria-describedby={`${id}-help ${id}-problem`}
        aria-invalid={problem !== undefined}
        autoComplete="off"
        spellCheck={false}
        readOnly={readOnly}
        value={text}
        onChange={(event) => {
          setActive(undefined);
          onType(event.target.value);
        }}
        onKeyDown={onKeyDown}
        className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-xl text-ink"
      />
      <Notice id={`${id}-problem`} text={problem} />
      <p role="status" className={isSeen ? '' : 'sr-only'}>
        {status}
      </p>
      {isOpen && (
        <ul
          id={`${id}-list`}
          role="listbox"
          aria-label={t('form.practices.list')}
          className="grid rounded-xl border border-soft"
        >
          {[...found, undefined].map((one, line) => (
            <li
              key={line}
              id={idOf(line)}
              role="option"
              aria-selected={line === active}
              // The keyboard stays in the field.
              onMouseDown={(event) => {
                event.preventDefault();
              }}
              onClick={() => {
                choose(line);
              }}
              className={`cursor-pointer border-line px-4 py-3 not-first:border-t aria-selected:underline aria-selected:outline-3 aria-selected:-outline-offset-3 aria-selected:outline-act ${one ? '' : 'font-semibold text-act'}`}
            >
              {one ? (
                <bdi>{t('form.practices.asListed', { ...one })}</bdi>
              ) : (
                t('form.practices.notListed')
              )}
            </li>
          ))}
        </ul>
      )}
      <Notice text={notFound} />
      {notFound && shown !== 'limit' && (
        <TextButton
          label={t('form.practices.again')}
          onClick={() => {
            setRound(round + 1);
          }}
        />
      )}
      {notFound && <TextButton label={t('form.practices.typeIt')} onClick={onNotListed} />}
    </div>
  );
}
