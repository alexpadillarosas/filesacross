import { useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { PaperToSign } from '../../api/paperForms';

interface Block {
  key: string;
  content: ReactNode;
  /** It is never the last one on a page: a heading, or the agreement above its signature. */
  staysWithNext?: boolean;
}

/** As wide as what the browser prints, and as high as what one page has room for above its foot. */
const PAPER = 'w-[180mm] h-[254mm]';
/** In points, so that it is as large on paper whatever the size of the letters on the screen is. */
const LETTERS = 'text-[10.5pt] leading-[1.4]';

const Line = ({ label }: { label: string }) => (
  <div className="grid gap-[6mm]">
    <p>{label}</p>
    <div className="h-[3mm] border-b border-code" />
  </div>
);

/** The words come from the server as they are signed. Nothing here adds to them. */
function blocksOf(paper: PaperToSign): Block[] {
  const { signing } = paper;
  const heading = (key: string, text: string): Block => ({
    key,
    content: <h3 className="pt-[2mm] text-[12pt] font-bold">{text}</h3>,
    staysWithNext: true,
  });
  const { length } = signing.choices;
  return [
    {
      key: 'practice',
      // The logo of the practice comes here, above its name (Story 4.12).
      content: (
        <div>
          <p className="text-[12pt] font-bold">{paper.practice}</p>
          <p>
            {paper.practiceDetail.label}: {paper.practiceDetail.value}
          </p>
        </div>
      ),
    },
    {
      key: 'name',
      content: <h2 className="text-[16pt] leading-tight font-bold">{paper.title}</h2>,
      staysWithNext: true,
    },
    { key: 'intro', content: <p>{paper.intro}</p> },
    heading('details-heading', paper.detailsHeading),
    {
      key: 'details',
      content: (
        <dl className="grid gap-[1mm]">
          {paper.details.map(({ label, value }) => (
            <div key={label}>
              <dt className="inline">{label}: </dt>
              <dd className="inline font-semibold">{value}</dd>
            </div>
          ))}
        </dl>
      ),
    },
    heading('agree-heading', paper.agreeHeading),
    { key: 'agree', content: <p>{paper.agree}</p> },
    heading('know-heading', paper.knowHeading),
    ...paper.know.map((text, place) => ({
      key: `know-${String(place)}`,
      content: <p>{text}</p>,
    })),
    heading('signing-heading', signing.heading),
    ...signing.lines.map((label) => ({
      key: `line-${label}`,
      content: <Line label={label} />,
      staysWithNext: true,
    })),
    ...(length > 0
      ? [
          {
            key: 'signs-as',
            staysWithNext: true,
            content: (
              <div className="grid gap-[2mm]">
                <p>{signing.signsAs}</p>
                <ul className="grid gap-[2mm]">
                  {signing.choices.map((choice, place) => (
                    <li key={choice} className="flex items-end gap-[3mm]">
                      <span className="size-[4.5mm] shrink-0 border border-code" />
                      <span>{choice}</span>
                      {place === length - 1 && (
                        <span className="h-[5mm] grow border-b border-code" />
                      )}
                    </li>
                  ))}
                </ul>
              </div>
            ),
          },
        ]
      : []),
    { key: 'agreement', content: <p>{signing.agreement}</p>, staysWithNext: true },
    {
      key: 'signature',
      content: (
        <div className="grid grid-cols-[2fr_1fr] gap-[8mm] pt-[8mm]">
          {[signing.signature, signing.date].map((label) => (
            <div key={label} className="border-t border-code pt-[1mm]">
              {label}
            </div>
          ))}
        </div>
      ),
    },
  ];
}

/** How many blocks each page has. What belongs together moves to the next page together. */
export function pagesOf(
  blocks: readonly { height: number; staysWithNext: boolean }[],
  room: number,
): number[] {
  const pages: number[] = [0];
  let used = 0;
  let group = { count: 0, height: 0 };
  for (const { height, staysWithNext } of blocks) {
    group = { count: group.count + 1, height: group.height + height };
    if (staysWithNext) {
      continue;
    }
    if (used > 0 && used + group.height > room) {
      pages.push(0);
      used = 0;
    }
    pages[pages.length - 1] = (pages.at(-1) ?? 0) + group.count;
    used += group.height;
    group = { count: 0, height: 0 };
  }
  return pages;
}

const Written = ({ content }: { content: ReactNode }) => (
  <div data-block className="pb-[3mm]">
    {content}
  </div>
);

/**
 * The pages as they are printed, each with its foot. No browser prints "page 1 of 2" by itself, so
 * everything is measured first at the width of the paper, and then put on pages.
 */
export function PaperSheets({ paper }: { paper: PaperToSign }) {
  const { t } = useTranslation();
  const ruler = useRef<HTMLDivElement>(null);
  const [pages, setPages] = useState<number[]>();
  const blocks = blocksOf(paper);
  useLayoutEffect(() => {
    if (ruler.current) {
      const { current } = ruler;
      const heights = [...current.querySelectorAll('[data-block]')].map(
        (block) => block.getBoundingClientRect().height,
      );
      setPages(
        pagesOf(
          blocksOf(paper).map(({ staysWithNext = false }, place) => ({
            height: heights[place] ?? 0,
            staysWithNext,
          })),
          current.getBoundingClientRect().height,
        ),
      );
    }
  }, [paper]);
  if (!pages) {
    return (
      <div className="relative h-0 overflow-hidden">
        <div ref={ruler} className={`invisible absolute wrap-anywhere ${PAPER} ${LETTERS}`}>
          {blocks.map(({ key, content }) => (
            <Written key={key} content={content} />
          ))}
        </div>
      </div>
    );
  }
  return (
    <article aria-label={t('paper.sheets')} className="grid gap-4 print:block">
      {pages.map((count, place) => {
        const first = pages.slice(0, place).reduce((sum, one) => sum + one, 0);
        const here = blocks.slice(first, first + count);
        return (
          <section
            key={here[0]?.key}
            className={`flex flex-col rounded-2xl border border-line bg-codebg p-6 wrap-anywhere text-code ${LETTERS} print:h-[264mm] print:w-[180mm] print:break-inside-avoid print:overflow-hidden print:rounded-none print:border-0 print:p-0 ${place < pages.length - 1 ? 'print:break-after-page' : ''}`}
          >
            {here.map(({ key, content }) => (
              <Written key={key} content={content} />
            ))}
            <p className="mt-auto border-t border-code pt-[1mm] text-[9pt]">
              {t('paper.foot', {
                reference: paper.reference,
                version: paper.version,
                page: place + 1,
                of: pages.length,
              })}
            </p>
          </section>
        );
      })}
    </article>
  );
}
