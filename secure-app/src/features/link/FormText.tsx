import { useTranslation } from 'react-i18next';
import type { SentForm } from '../../api/sentRequest';
import { Drawing } from '../../shared/Drawing';
import { Lines } from '../../shared/Lines';
import { HEIGHT, WIDTH } from '../../shared/strokes';

type Line = SentForm['lines'][number];

/** Details that follow each other are one list. */
function inBlocks(lines: Line[]): Line[][] {
  const blocks: Line[][] = [];
  for (const line of lines) {
    const last = blocks.at(-1);
    if (line.kind === 'DETAIL' && last?.[0]?.kind === 'DETAIL') {
      last.push(line);
    } else {
      blocks.push([line]);
    }
  }
  return blocks;
}

/** The words come from the server as they were signed. Nothing here adds to them. */
export function FormText({ form }: { form: SentForm }) {
  const { t } = useTranslation();
  return (
    <div className="grid gap-4 pt-4">
      <h3 className="text-lg font-bold">{t('link.request.copyFor', { name: form.oldPractice })}</h3>
      {inBlocks(form.lines).map((block, place) => (
        <Block key={place} block={block} />
      ))}
    </div>
  );
}

function Block({ block }: { block: Line[] }) {
  const { t } = useTranslation();
  const [first] = block;
  switch (first?.kind) {
    case 'HEADING':
      return <h4 className="font-bold">{first.text}</h4>;
    case 'PARAGRAPH':
      return <p>{first.text}</p>;
    case 'DETAIL':
      return (
        <Lines
          lines={block.map(({ label, text }) => ({ label: label ?? '', value: text ?? '' }))}
        />
      );
    case 'DRAWING':
      return (
        <svg
          viewBox={`0 0 ${String(WIDTH)} ${String(HEIGHT)}`}
          role="img"
          aria-label={t('link.request.drawing')}
          className="block w-full max-w-md rounded-xl border border-line"
        >
          <Drawing strokes={first.strokes ?? []} />
        </svg>
      );
    default:
      return null;
  }
}
