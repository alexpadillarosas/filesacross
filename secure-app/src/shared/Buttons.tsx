import type { ReactNode } from 'react';

interface ButtonProps {
  label: string;
  /** What it is about, for those who hear the page, when more than one says the same. */
  about?: string;
  /** Without it, the button sends its form. */
  onClick?: () => void;
  /** It stays reachable while something is being sent, so the keyboard keeps its place. */
  busy?: boolean;
  /** Only for one that stays pressed until it is pressed again. */
  isPressed?: boolean;
}

function Plain({
  label,
  about,
  onClick,
  busy = false,
  isPressed,
  look,
}: ButtonProps & { look: string }): ReactNode {
  return (
    <button
      type={onClick ? 'button' : 'submit'}
      aria-disabled={busy}
      aria-pressed={isPressed}
      aria-label={about === undefined ? undefined : `${label}: ${about}`}
      onClick={busy ? undefined : onClick}
      className={`cursor-pointer aria-disabled:cursor-progress ${look}`}
    >
      {label}
    </button>
  );
}

export const MainButton = (props: ButtonProps) => (
  <Plain {...props} look="w-full rounded-xl bg-act px-4 py-3 font-bold text-on hover:bg-act2" />
);

/** One of several that weigh the same, so that none of them looks like the one to press. */
export const ChoiceButton = (props: ButtonProps) => (
  <Plain
    {...props}
    look="size-full rounded-xl border-2 border-act bg-paper px-4 py-3 font-bold text-act"
  />
);

const TEXT = 'justify-self-start rounded py-1 text-left text-act underline';

/** For what is less important than the main button. */
export const TextButton = (props: ButtonProps) => <Plain {...props} look={TEXT} />;

/** The same for another page of this app. */
export const TextLink = ({ label, to }: { label: string; to: string }) => (
  <a href={to} className={TEXT}>
    {label}
  </a>
);
