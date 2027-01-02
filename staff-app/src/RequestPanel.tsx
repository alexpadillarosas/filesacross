import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { Link } from 'react-router';
import { keyOf, type OpenRequest } from './api/openRequests';
import { isAsOnMap } from './asOnMap';
import { keepPack } from './features/map/keptMap';
import { MAP } from './features/map/look';
import { useOpenQuestion, type OpenAnswer } from './features/map/openQuestion';
import { WithoutNames } from './features/requests/withoutNames';
import { Panel } from './layout/Panel';
import { isEnded, OpenedParts, useOpenedRequest } from './OpenedRequest';
import { LINK } from './shared/link';
import { News } from './shared/News';
import { OutOfDate } from './shared/OutOfDate';
import { isPlainPress } from './shared/plainPress';
import { ToggleButton } from './shared/ToggleButton';
import { useNamesHidden } from './shared/useNamesHidden';
import { useRepeatedly } from './shared/useRepeatedly';
import { useRetry } from './shared/useRetry';

/** In seconds. The server says it with each answer. */
const USUAL_PAUSE = 15;

interface RequestPanelProps {
  practice: string;
  request: string;
  /** Of whoever is signed in. */
  email: string;
  isPracticeAdmin: boolean;
  /** What the Map shows, or nothing while there is no Map. */
  requests: OpenRequest[] | undefined;
  /** It asks for them, so nothing else has to. */
  isMapThere: boolean;
  isBeside: boolean;
  /** How often the server refused what is beside it. */
  refusals: number;
  /** To every open Request of its Old Practice. */
  onIsland: (island: string) => void;
  /** With its Old Practice, because its boat can have gone, and as the panel itself does. */
  onClose: (island?: string, from?: Element) => void;
  /** The server refused what is asked for here in place of the Map. */
  onRefused: () => void;
  onSessionChanged: () => void;
}

/** One Request beside the Map: the same parts as on its own page, and nothing that only this has. */
export function RequestPanel(props: RequestPanelProps) {
  const { practice, request, email, isPracticeAdmin, requests, isBeside, refusals } = props;
  const { isMapThere, onIsland, onClose, onRefused, onSessionChanged } = props;
  const { t } = useTranslation();
  const opened = useOpenedRequest({ practice, request, email, onSessionChanged });
  const { found, news, loadAgain, hide, isUnsure, reload, isOld } = opened;
  const shown = found?.result === 'done' ? found.shown : undefined;
  const row = requests?.find(({ id }) => id === request);

  const { pack } = shown ?? {};
  useEffect(() => {
    if (pack !== undefined) {
      keepPack(`${practice} ${email}`, request, pack);
    }
  }, [practice, email, request, pack]);

  /** Without a Map, this asks by itself. */
  const [own, setOwn] = useState<OpenRequest[]>();
  if (isMapThere && own) {
    setOwn(undefined);
  }
  const all = requests ?? own;
  const compared = useRef<{ all: OpenRequest[]; row: OpenRequest | undefined }>(undefined);
  useEffect(() => {
    // Whatever is asked for now can be newer than the Map.
    if (!all || !shown || reload === 'loading' || compared.current?.all === all) {
      return;
    }
    const now = all.find(({ id }) => id === request);
    const isSame = isAsOnMap(shown, now, compared.current?.row);
    compared.current = { all, row: now };
    if (!isSame) {
      loadAgain();
    }
  }, [all, shown, reload, request, loadAgain]);
  const isLoading = useRef(false);
  useEffect(() => {
    isLoading.current = reload === 'loading';
  }, [reload]);
  const loadUnlessLoading = useCallback(() => {
    if (!isLoading.current) {
      loadAgain();
    }
  }, [loadAgain]);
  useRetry(isOld || isUnsure, reload !== 'failed', loadAgain);
  const refused = useRef(refusals);
  useEffect(() => {
    if (refused.current !== refusals) {
      refused.current = refusals;
      // Nothing of the practice is seen here either, until the server gives it again.
      hide();
    }
  }, [refusals, hide]);

  const { areHidden } = useNamesHidden();
  /** Somebody wants to see whose it is, although names are hidden. */
  const [details, setDetails] = useState({ areShown: false, areHidden });
  if (details.areHidden !== areHidden) {
    // It was pressed again.
    setDetails({ areShown: false, areHidden });
  }
  const isShort = areHidden && !(details.areShown && details.areHidden);
  /** Where they go on, once it is there. */
  const [goTo, setGoTo] = useState<{ place: string }>();
  const showDetails = useCallback((place: string) => {
    setDetails({ areShown: true, areHidden: true });
    setGoTo({ place });
  }, []);
  useLayoutEffect(() => {
    if (goTo) {
      document.getElementById(goTo.place)?.focus();
    }
  }, [goTo]);

  const { id, name, state } = shown?.oldPractice ?? row?.oldPractice ?? {};
  // Without a state, a patient wrote it, and it is only known on that form.
  const typedIn = state ? undefined : (pack ?? row?.oldPractice.typedIn);
  const island = id && keyOf({ id, ...(typedIn && { typedIn }) });
  const close = useCallback(
    (from?: Element) => {
      onClose(island, from);
    },
    [onClose, island],
  );
  const isFinished = shown && isEnded(shown) && requests && !row;
  return (
    <Panel
      title={row?.reference ?? shown?.reference ?? t('requests.oneTitle')}
      isBeside={isBeside}
      beside={MAP}
      onClose={close}
      ways={
        <>
          <Link to={`/requests/${request}`} className={LINK}>
            {t('map.panel.own')}
          </Link>
          {requests && island && (
            <Link
              to={`/map/old-practice/${island}`}
              replace
              className={`${LINK} wrap-anywhere`}
              onClick={(event) => {
                if (isPlainPress(event)) {
                  onIsland(island);
                }
              }}
            >
              {t('map.panel.all', { name })}
            </Link>
          )}
        </>
      }
    >
      {areHidden && (
        <ToggleButton
          label={t('map.panel.details')}
          isPressed={!isShort}
          onPress={(areShown) => {
            setDetails({ areShown, areHidden });
          }}
        />
      )}
      {isMapThere ? (
        <OutOfDate isShown={isOld && !isUnsure} />
      ) : (
        <AskWithoutMap
          {...{ practice, email, onRefused }}
          isOld={isOld && !isUnsure}
          onRequests={setOwn}
          onUnknown={loadUnlessLoading}
        />
      )}
      <p aria-live="polite" className={isFinished ? 'rounded-xl bg-sea px-4 py-3' : 'sr-only'}>
        {isFinished && t('map.panel.finished')}
      </p>
      <News text={news && t('signedForm.news')} />
      <WithoutNames value={isShort ? showDetails : undefined}>
        <OpenedParts of={opened} isPracticeAdmin={isPracticeAdmin} isShort={isShort} />
      </WithoutNames>
    </Panel>
  );
}

interface AskWithoutMapProps {
  practice: string;
  email: string;
  /** What is shown is old for another reason. */
  isOld: boolean;
  onRequests: (requests: OpenRequest[]) => void;
  /** There are too many, so nothing says whether this one changed. */
  onUnknown: () => void;
  onRefused: () => void;
}

/**
 * In a narrow window, during a search, and with too many Requests to draw, nothing else tells the panel
 * about a change. None of its questions counts as another opening.
 */
function AskWithoutMap(props: AskWithoutMapProps) {
  const { practice, email, isOld, onRequests, onUnknown, onRefused } = props;
  const { ask, keep } = useOpenQuestion(practice, email);
  const onAnswer = useCallback(
    (answer: OpenAnswer) => {
      if (typeof answer === 'string') {
        keep(undefined);
        onRefused();
        return USUAL_PAUSE;
      }
      const now = 'requests' in answer ? answer.now : answer;
      keep(now);
      if (!now.mark) {
        onUnknown();
      } else if ('requests' in answer) {
        onRequests(answer.requests);
      }
      return now.askAgainSeconds;
    },
    [keep, onRequests, onUnknown, onRefused],
  );
  const { hasFailed } = useRepeatedly({ ask, onAnswer, startAfter: USUAL_PAUSE });
  return <OutOfDate isShown={isOld || hasFailed} />;
}
