import { useCallback, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { whoOpenedRequest } from '../../api/requests';
import { TextButton } from '../../shared/TextButton';
import { useMomentText } from '../../shared/useMomentText';
import { PartsEnd } from './PartsEnd';
import { partOf, useParts } from './useParts';

interface ViewedByProps {
  practice: string;
  /** Of whoever is signed in. */
  email: string;
  request: string;
  onSessionChanged: () => void;
}

/** Who opened a Request, only for Practice Admins. It is loaded when somebody wants to see it. */
export function ViewedBy(props: ViewedByProps) {
  const { t } = useTranslation();
  const [isOpen, setOpen] = useState(false);
  const heading = useRef<HTMLHeadingElement>(null);
  return (
    <section className="grid gap-3">
      <h2 ref={heading} tabIndex={-1} className="text-lg font-bold outline-none">
        {t('viewed.title')}
      </h2>
      {isOpen ? (
        <Openings {...props} />
      ) : (
        <TextButton
          label={t('viewed.show')}
          onClick={() => {
            setOpen(true);
            // The button goes.
            heading.current?.focus();
          }}
        />
      )}
    </section>
  );
}

function Openings({ practice, email, request, onSessionChanged }: ViewedByProps) {
  const { t } = useTranslation();
  const momentText = useMomentText();
  const load = useCallback(
    async (before: string | undefined, signal: AbortSignal) => {
      const answer = await whoOpenedRequest(practice, email, request, before, signal);
      return partOf(answer, ({ openings, more }) => ({
        rows: openings,
        next: more ? openings.at(-1)?.id : undefined,
      }));
    },
    [practice, email, request],
  );
  const parts = useParts(load, onSessionChanged);
  return (
    <>
      <ul className="grid gap-2">
        {parts.rows?.map(({ id, name, at }) => (
          <li key={id} id={id} tabIndex={-1} className="wrap-anywhere">
            {t('viewed.entry', { name: name ?? t('history.actor.PERSON'), moment: momentText(at) })}
          </li>
        ))}
      </ul>
      <PartsEnd of={parts} label={t('viewed.more')} />
    </>
  );
}
