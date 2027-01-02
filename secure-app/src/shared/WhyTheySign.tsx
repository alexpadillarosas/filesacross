import { useId } from 'react';
import { useTranslation } from 'react-i18next';
import type { Authority } from '../api/forms';
import { Notice } from './Notice';
import { TextField } from './TextField';

const AUTHORITIES: readonly Authority[] = ['PARENT', 'GUARDIAN', 'ATTORNEY', 'OTHER'];

interface WhyTheySignProps {
  /** The Patient, for whom somebody else signs. */
  name: string;
  /** Left out as long as nothing is chosen. */
  authority: Authority | undefined;
  /** Only for something else. */
  words: string | undefined;
  onType: (typed: { authority: Authority } | { words: string }) => void;
  readOnly: boolean;
  noAuthority: string | undefined;
  wrongWords: string | undefined;
}

/** Why somebody may sign for the Patient. */
export function WhyTheySign(props: WhyTheySignProps) {
  const { name, authority, words, onType, readOnly, noAuthority, wrongWords } = props;
  const { t } = useTranslation();
  const id = useId();
  return (
    <>
      {/* No fieldset: Safari doesn't break the lines of a long legend anew when the page gets narrower. */}
      <div
        role="radiogroup"
        aria-labelledby={`${id}-label`}
        aria-invalid={noAuthority !== undefined}
        aria-describedby={`${id}-problem`}
        className="grid gap-2"
      >
        <p id={`${id}-label`} className="font-semibold">
          {t('who.authority', { name })}
        </p>
        {AUTHORITIES.map((one) => (
          <label
            key={one}
            className="flex cursor-pointer items-center gap-3 rounded-xl border border-soft px-4 py-3"
          >
            <input
              type="radio"
              name={id}
              value={one}
              checked={authority === one}
              // What is on its way can't change any more.
              disabled={readOnly && authority !== one}
              onChange={() => {
                onType({ authority: one });
              }}
              className="size-5 shrink-0 accent-act"
            />
            {t(`who.${one}`)}
          </label>
        ))}
        <Notice id={`${id}-problem`} text={noAuthority} />
      </div>
      {authority === 'OTHER' && (
        <TextField
          label={t('who.words')}
          help={t('who.wordsHelp')}
          value={words ?? ''}
          onChange={(typed) => {
            onType({ words: typed });
          }}
          readOnly={readOnly}
          problem={wrongWords}
        />
      )}
    </>
  );
}
