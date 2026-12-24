import type { ReactNode } from 'react';
import { useTranslation } from 'react-i18next';

/** One message in the middle of the page, under the product name. */
export function Page({ children }: { children: ReactNode }) {
  const { t } = useTranslation();
  return (
    <main className="grid min-h-dvh place-items-center bg-sea p-6 text-ink">
      <section className="grid w-full max-w-md gap-6 rounded-3xl border border-line bg-paper p-8 text-center">
        <h1 className="text-3xl font-bold">{t('product')}</h1>
        {children}
      </section>
    </main>
  );
}
