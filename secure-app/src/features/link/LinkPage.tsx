import { useEffect, useState, useSyncExternalStore, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { ShownLink } from '../../api/links';
import { Page } from '../../layout/Page';
import { MainButton, TextButton, TextLink } from '../../shared/Buttons';
import { Warning } from '../../shared/Warning';
import { TYPE_REFERENCE } from './address';
import { EnterCode } from './EnterCode';
import { RequestPage } from './RequestPage';
import { SendingProblem } from './SendingProblem';
import { createLink, type LinkStore, type LinkView } from './store';

/** The page of an Upload Link. Only {@link RequestPage} says anything about the Patient. */
export function LinkPage() {
  const { t } = useTranslation();
  const [store] = useState(createLink);
  const view = useSyncExternalStore(store.subscribe, store.now);
  useEffect(() => store.start(), [store]);
  const { place } = view;
  switch (place.at) {
    case 'opening':
      return (
        <Page title={t('link.opening.title')}>
          <p>{t('link.opening.waiting')}</p>
        </Page>
      );
    case 'not-opened':
      return (
        <Page title={t('link.opening.title')} status={t('status.problem')}>
          <MainButton label={t('link.opening.again')} onClick={store.openAgain} />
        </Page>
      );
    case 'unknown':
      return <Words title={t('link.unknown.title')} text={t('link.unknown.text')} />;
    case 'lost':
      return (
        <Words title={t('link.lost.title')} text={t('link.lost.text')}>
          <TextLink label={t('reference.go')} to={TYPE_REFERENCE} />
        </Words>
      );
    case 'no-cookies':
      return <Words title={t('link.noCookies.title')} text={t('link.noCookies.text')} />;
    case 'left':
      return (
        <Words title={t('link.left.title')} text={t('link.left.text')}>
          <TextLink label={t('reference.go')} to={TYPE_REFERENCE} />
        </Words>
      );
    case 'not-left':
      return (
        <Page title={t('link.notLeft.title')}>
          <p>{t('link.notLeft.text')}</p>
          <MainButton label={t('link.notLeft.again')} busy={view.busy} onClick={store.leave} />
        </Page>
      );
    case 'closed':
      return (
        <Page title={t('link.timedOut.title')}>
          <p>{t('link.closed.text')}</p>
          <MainButton label={t('link.timedOut.again')} onClick={store.openAgain} />
        </Page>
      );
    case 'timed-out':
      return (
        <Page title={t('link.timedOut.title')}>
          <p>{t('link.timedOut.text')}</p>
          <MainButton label={t('link.timedOut.again')} onClick={store.openAgain} />
        </Page>
      );
    case 'shown':
      return <Shown link={place.link} isTyping={place.isTyping} view={view} store={store} />;
  }
}

function Words({ title, text, children }: { title: string; text: string; children?: ReactNode }) {
  return (
    <Page title={title}>
      <p>{text}</p>
      {children}
    </Page>
  );
}

interface ShownProps {
  link: ShownLink;
  isTyping: boolean;
  view: LinkView;
  store: LinkStore;
}

function Shown({ link, isTyping, view, store }: ShownProps) {
  const { t } = useTranslation();
  const { practice } = link;
  if (link.state === 'ON_HOLD' || !practice) {
    return (
      <Page title={t('link.hold.title')}>
        <p>{t('link.hold.text')}</p>
        {practice && <p>{t('link.hold.phone', practice)}</p>}
      </Page>
    );
  }
  if (link.state === 'LOCKED') {
    return <Words title={t('link.locked.title')} text={t('link.locked.text', practice)} />;
  }
  if (link.state === 'ENDED') {
    return <Words title={t('link.ended.title')} text={t('link.ended.text', practice)} />;
  }
  if (link.visit) {
    return (
      <>
        <RequestPage view={view} store={store} />
        {view.warning !== undefined && (
          <Warning
            title={t('link.warning.title')}
            text={t('link.warning.text', { count: view.warning })}
            problem={
              view.unreachable
                ? t('link.warning.notSent')
                : view.waiting
                  ? t('link.warning.waiting')
                  : undefined
            }
            button={t('link.warning.stay')}
            onPress={store.needMoreTime}
          />
        )}
      </>
    );
  }
  if (isTyping) {
    return (
      <EnterCode practice={practice} rememberDays={link.rememberDays} view={view} store={store} />
    );
  }
  const { busy, problem } = view;
  return (
    <Page title={t('link.ask.title', practice)}>
      <p>{t('link.ask.text')}</p>
      <SendingProblem problem={problem} />
      <MainButton
        label={t(busy ? 'link.ask.busy' : 'link.ask.send')}
        busy={busy}
        onClick={store.askForCode}
      />
      {link.codeOpen && <TextButton label={t('link.ask.have')} onClick={store.typeCode} />}
      <p>{t('link.ask.checked', practice)}</p>
    </Page>
  );
}
