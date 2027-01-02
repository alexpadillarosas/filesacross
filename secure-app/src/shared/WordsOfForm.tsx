import { useId, type ReactNode } from 'react';
import type { SignerForm } from '../api/forms';
import { Lines } from './Lines';

type Words = Pick<
  SignerForm,
  | 'intro'
  | 'detailsHeading'
  | 'details'
  | 'who'
  | 'agreeHeading'
  | 'oldPractices'
  | 'knowHeading'
  | 'know'
>;

/** All of the form, in the words that the server signs. Nothing here may add to them. */
export const WordsOfForm = ({ says }: { says: Words }) => (
  <>
    <p>{says.intro}</p>
    <Part title={says.detailsHeading}>
      <Lines lines={says.details} />
    </Part>
    {says.who && (
      <Part title={says.who.heading}>
        <Lines lines={says.who.details} />
        <p>{says.who.text}</p>
      </Part>
    )}
    <Part title={says.agreeHeading}>
      <Paragraphs texts={says.oldPractices} />
    </Part>
    <Part title={says.knowHeading}>
      <Paragraphs texts={says.know} />
    </Part>
  </>
);

const Paragraphs = ({ texts }: { texts: readonly string[] }) =>
  texts.map((text, place) => <p key={place}>{text}</p>);

function Part({ title, children }: { title: string; children: ReactNode }) {
  const id = useId();
  return (
    <section aria-labelledby={id} className="grid gap-3">
      <h2 id={id} className="text-xl font-bold">
        {title}
      </h2>
      {children}
    </section>
  );
}
