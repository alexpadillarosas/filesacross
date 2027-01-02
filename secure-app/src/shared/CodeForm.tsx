import {
  useId,
  useLayoutEffect,
  useRef,
  useState,
  type ReactNode,
  type SyntheticEvent,
} from 'react';
import { useTranslation } from 'react-i18next';
import { MainButton } from './Buttons';
import { Notice } from './Notice';

interface CodeFormProps {
  /** What the code is, above the box. */
  children: ReactNode;
  /** 0 when no browser is remembered. */
  rememberDays: number;
  busy: boolean;
  /** Why the code that was typed opened nothing. */
  problem: string | undefined;
  /** Whether the code itself wasn't accepted. */
  isRefused: boolean;
  /** Another one each time that a code opened nothing, also for the same reason. */
  news: object | undefined;
  onEnter: (code: string, remember: boolean) => void;
  /** What the code opens, on the button. */
  button?: string;
}

/** The box for the code from the email, whether somebody came with a link or a Reference. */
export function CodeForm(props: CodeFormProps) {
  const { children, rememberDays, busy, problem, isRefused, news, onEnter } = props;
  const { t } = useTranslation();
  const { button = t('link.code.open') } = props;
  const id = useId();
  const field = useRef<HTMLInputElement>(null);
  const [typed, setTyped] = useState('');
  const [remember, setRemember] = useState(false);
  const send = (event: SyntheticEvent) => {
    event.preventDefault();
    onEnter(typed, remember);
  };
  useLayoutEffect(() => {
    // When another code couldn't be sent, the keyboard stays on that button.
    if (news) {
      field.current?.focus();
    }
  }, [news]);
  return (
    <>
      <p id={`${id}-help`}>{children}</p>
      <form onSubmit={send} noValidate className="grid gap-5">
        <div className="grid gap-2">
          <label htmlFor={id} className="font-semibold">
            {t('link.code.label')}
          </label>
          {/* As long as it likes to be: a pasted code can bring spaces with it, and the server judges. */}
          <input
            ref={field}
            id={id}
            type="text"
            inputMode="numeric"
            autoComplete="one-time-code"
            spellCheck={false}
            readOnly={busy}
            value={typed}
            onChange={(event) => {
              setTyped(event.target.value);
            }}
            aria-describedby={`${id}-help ${id}-problem`}
            aria-invalid={isRefused}
            className="w-full rounded-xl border border-soft bg-paper px-4 py-3 text-xl text-ink"
          />
          <Notice id={`${id}-problem`} text={problem} />
        </div>
        {rememberDays > 0 && (
          <div className="grid gap-1">
            <label className="flex cursor-pointer items-center gap-3">
              <input
                type="checkbox"
                checked={remember}
                disabled={busy}
                onChange={(event) => {
                  setRemember(event.target.checked);
                }}
                aria-describedby={`${id}-remember`}
                className="size-5 shrink-0 accent-act"
              />
              {t('link.code.remember')}
            </label>
            <p id={`${id}-remember`} className="text-soft">
              {t('link.code.rememberHelp', { count: rememberDays })}
            </p>
          </div>
        )}
        <MainButton label={busy ? t('link.code.busy') : button} busy={busy} />
      </form>
    </>
  );
}
