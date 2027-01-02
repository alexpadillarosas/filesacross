import { useEffect, useState, useSyncExternalStore, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import type { ShownLink } from '../../api/links';
import { Page } from '../../layout/Page';
import { MainButton, TextButton, TextLink } from '../../shared/Buttons';
import { Notice } from '../../shared/Notice';
import { Warning } from '../../shared/Warning';
import { TYPE_REFERENCE } from './address';
import { EnterCode } from './EnterCode';
import { RequestPage } from './RequestPage';
import { AddingPage } from './upload/AddingPage';
import { Received } from './upload/Received';
import { SendingProblem } from './SendingProblem';
import { createLink, type LinkStore, type LinkView } from './store';

/** The page of an Upload Link. Only {@link RequestPage} says anything about the Patient. */
export function LinkPage() {
  const { t } = useTranslation();
  const [store] = useState(createLink);
  const view = useSyncExternalStore(store.subscribe, store.now);
  useEffect(() => store.start(), [store]);
  const { place } = view;
  const kept = <Kept practice={view.kept} />;
  switch (place.at) {
    case 'opening':
      return (
        <Page title={t('link.opening.title')}>
          {kept}
          <p>{t('link.opening.waiting')}</p>
        </Page>
      );
    case 'not-opened':
      return (
        <Page title={t('link.opening.title')} status={t('status.problem')}>
          {kept}
          <MainButton label={t('link.opening.again')} onClick={store.openAgain} />
        </Page>
      );
    case 'unknown':
      return <Words title={t('link.unknown.title')} text={t('link.unknown.text')} news={kept} />;
    case 'lost':
      return (
        <Words title={t('link.lost.title')} text={t('link.lost.text')} news={kept}>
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
    case 'answered': {
      const { kind, practice } = place;
      return (
        <Page title={t('link.answer.thanksTitle', practice)}>
          <p>{t(`link.answer.next.${kind}`, practice)}</p>
          <p>{t('link.answer.ended')}</p>
          <p>{t('link.answer.mistake', practice)}</p>
        </Page>
      );
    }
    case 'received':
      return (
        <Received
          practice={place.practice}
          record={place.sent?.record}
          missing={place.missing}
          invitation={place.sent?.invitation}
          {...{ ending: place.ending, added: place.added }}
        />
      );
    case 'closed':
      return (
        <Page title={t('link.timedOut.title')}>
          {kept}
          <p>{t('link.closed.text')}</p>
          <MainButton label={t('link.timedOut.again')} onClick={store.openAgain} />
        </Page>
      );
    case 'timed-out':
      return (
        <Page title={t('link.timedOut.title')}>
          {kept}
          <p>{t('link.timedOut.text')}</p>
          <MainButton label={t('link.timedOut.again')} onClick={store.openAgain} />
        </Page>
      );
    case 'shown':
      return <Shown link={place.link} isTyping={place.isTyping} view={view} store={store} />;
  }
}

/** That an answer counts, wherever its sender ends up. */
function Kept({ practice }: { practice: LinkView['kept'] }) {
  const { t } = useTranslation();
  return <Notice text={practice && t('link.answer.kept', practice)} />;
}

interface WordsProps {
  title: string;
  text: string;
  news?: ReactNode;
  children?: ReactNode;
}

function Words({ title, text, news, children }: WordsProps) {
  return (
    <Page title={title}>
      {news}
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
  const kept = <Kept practice={view.kept} />;
  if (link.state === 'ON_HOLD' || !practice) {
    return (
      <Page title={t('link.hold.title')}>
        {kept}
        <p>{t(view.wasMissing > 0 && !practice ? 'link.hold.adding' : 'link.hold.text')}</p>
        {practice && <p>{t('link.hold.phone', practice)}</p>}
      </Page>
    );
  }
  if (link.state === 'LOCKED') {
    return (
      <Words title={t('link.locked.title')} text={t('link.locked.text', practice)} news={kept} />
    );
  }
  if (link.state === 'ENDED') {
    return (
      <Words title={t('link.ended.title')} text={t('link.ended.text', practice)} news={kept} />
    );
  }
  if (link.state === 'EXPIRED') {
    return (
      <Words
        title={t('link.expired.title')}
        text={
          view.wasMissing > 0
            ? t('link.expired.adding', { ...practice, count: view.wasMissing })
            : t('link.expired.text', practice)
        }
        news={kept}
      />
    );
  }
  if (link.state === 'STOPPED') {
    return (
      <Page title={t('link.stopped.title')}>
        {kept}
        <p>{t('link.stopped.text')}</p>
        <p>{t('link.stopped.phone', practice)}</p>
      </Page>
    );
  }
  if (link.visit) {
    return (
      <>
        {link.state === 'FOR_MISSING_FILE' && view.uploads ? (
          <AddingPage practice={practice} view={view} store={store} uploads={view.uploads} />
        ) : (
          <RequestPage view={view} store={store} />
        )}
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
      {kept}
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
