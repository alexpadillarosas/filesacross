import { LAVENDER, showPalette } from '@filesacross/ui-tokens/palettes';
import { useEffect, useLayoutEffect, useState, type ReactNode } from 'react';
import { useTranslation } from 'react-i18next';
import { Link, Navigate, Route, Routes, useLocation, useNavigate, useParams } from 'react-router';
import type { OldPractice } from './api/directory';
import type { NewCodes } from './api/recoveryCodes';
import { OwnPractice } from './features/home/OwnPractice';
import { SignOut } from './features/home/SignOut';
import { Suspended } from './features/home/Suspended';
import { belongs, isReset, type Person, type Place } from './api/people';
import { ModeChoice } from './features/appearance/ModeChoice';
import { PaletteChoice } from './features/appearance/PaletteChoice';
import { ChangesOfPractices } from './features/address-changes/ChangesOfPractices';
import { WaitingChanges } from './features/address-changes/WaitingChanges';
import { CallsOfPractices } from './features/old-practice-calls/CallsOfPractices';
import { WaitingCalls } from './features/old-practice-calls/WaitingCalls';
import { InvitationForm } from './features/people/InvitationForm';
import { InviteForm } from './features/people/InviteForm';
import { PeopleList } from './features/people/PeopleList';
import { PracticeAdminReset } from './features/people/PracticeAdminReset';
import { ResetForm, useResetDone } from './features/people/ResetForm';
import { PersonForm, RemoveForm, StaffForm } from './features/people/PersonForm';
import { Poster } from './features/public-page/Poster';
import { PublicPagePart } from './features/public-page/PublicPagePart';
import { PracticeChecks } from './features/practice-checks/PracticeChecks';
import { EmailList } from './features/email-words/EmailList';
import { PracticeSettings } from './features/practice-settings/PracticeSettings';
import { NewPracticeForm } from './features/practices/NewPracticeForm';
import { PracticeList } from './features/practices/PracticeList';
import { ChangeList } from './features/practice-changes/ChangeList';
import { VisitList } from './features/practice-help/VisitList';
import { forgetNotes, keepNotesOnlyOf } from './features/requests/keptNote';
import { forgetMap, forgetPanel, forgetPanelOfOthers } from './features/map/keptMap';
import { CALLS, EVERYTHING, forgetTask } from './features/needs-you/keptTask';
import { PaperPrint } from './features/requests/PaperPrint';
import { forgetPlace } from './features/requests/keptPlace';
import { forgetSearch, keepSearchOnlyOf } from './features/requests/keptSearch';
import { ChangePassword } from './features/security/ChangePassword';
import { FirstCodes } from './features/security/FirstCodes';
import { ForgetComputers } from './features/security/ForgetComputers';
import { RenewCodes } from './features/security/RenewCodes';
import { SaveCodes } from './features/security/SaveCodes';
import { NewApp } from './features/set-up/NewApp';
import { SetUpPage, type Origin } from './features/set-up/SetUpPage';
import { SettingsList } from './features/settings/SettingsList';
import { SignInForm } from './features/sign-in/SignInForm';
import { HelpBar } from './layout/HelpBar';
import { Helping } from './layout/helping';
import { Page } from './layout/Page';
import type { DirectoryStart } from './shared/directoryStart';
import { Duplicate, Duplicates } from './Duplicates';
import { OldPracticePage } from './OldPracticePage';
import { OldPracticeSteps } from './OldPracticeSteps';
import { PasskeySecurity } from './PasskeySecurity';
import { Prepare } from './Prepare';
import { RequestMapPage } from './RequestMapPage';
import { PublicPageOfPractice } from './PublicPageOfPractice';
import { AllRequests, NeedsYouPage, OneRequest } from './Requests';
import { Stops } from './Stops';
import { Support, type SupportScreen } from './Support';
import { LINK } from './shared/link';
import { MainButton } from './shared/MainButton';
import { forgetFocus } from './shared/focus';
import { forgetOpenedPage } from './shared/openedPage';
import { NewRequestsStopped, NoNewRequests } from './shared/NoNewRequests';
import type { Status } from './shared/status';
import { TextButton } from './shared/TextButton';
import { timeOf, TimeZone } from './shared/times';
import { useSession } from './shared/useSession';

export function App() {
  return (
    <Routes>
      <Route path="/" element={<Start screen="home" />} />
      <Route path="/security" element={<Start screen="security" />} />
      <Route path="/appearance" element={<Start screen="appearance" />} />
      <Route path="/practice" element={<Start screen="practice" />} />
      <Route path="/practice/poster" element={<Start screen="poster" />} />
      <Route path="/practice/history" element={<Start screen="practice-history" />} />
      <Route path="/settings" element={<Start screen="settings" />} />
      <Route path="/email-words" element={<Start screen="email-words" />} />
      <Route path="/practices" element={<Start screen="practices" />} />
      <Route path="/old-practices" element={<Start screen="directory" />} />
      <Route path="/old-practice-calls" element={<Start screen="calls" />} />
      <Route path="/duplicates" element={<Start screen="duplicates" />} />
      <Route path="/duplicates/:entry" element={<Start screen="duplicate" />} />
      <Route path="/prepare" element={<Start screen="prepare" />} />
      <Route path="/prepare/:pack" element={<Start screen="prepare" />} />
      <Route path="/prepare/:pack/corrected" element={<Start screen="corrected" />} />
      <Route path="/prepare/:pack/another" element={<Start screen="another" />} />
      <Route path={EVERYTHING} element={<Start screen="needs-you" />} />
      <Route path={CALLS} element={<Start screen="needs-calls" />} />
      <Route path="/map" element={<Start screen="map" />} />
      <Route path="/map/:request" element={<Start screen="map" />} />
      <Route path="/map/old-practice/:entry" element={<Start screen="map" />} />
      <Route path="/requests" element={<Start screen="requests" />} />
      <Route path="/requests/finished" element={<Start screen="finished" />} />
      <Route path="/requests/:request" element={<Start screen="request" />} />
      <Route path="/requests/:request/form" element={<Start screen="paper-form" />} />
      <Route path="/people" element={<Start screen="team" />} />
      <Route path="/people/history" element={<Start screen="team-history" />} />
      <Route path="/practice-help" element={<Start screen="visits" />} />
      <Route path="/support" element={<Start screen="support" />} />
      <Route path="/support/problems" element={<Start screen="support-problems" />} />
      <Route path="/support/requests/:request" element={<Start screen="support-request" />} />
      <Route path="/support/log" element={<Start screen="support-log" />} />
      <Route path="/people/:practice" element={<Start screen="people" />} />
      <Route path="/checks/:practice" element={<Start screen="checks" />} />
      <Route path="/stops/:practice" element={<Start screen="stops" />} />
      <Route path="/public-pages/:practice" element={<Start screen="public-page" />} />
      <Route path="/set-up" element={<SetUp key="set-up" address="/set-up" origin="command" />} />
      <Route path="/join" element={<SetUp key="join" address="/join" origin="invitation" />} />
      <Route path="/reset" element={<SetUp key="reset" address="/reset" origin="reset" />} />
      <Route path="*" element={<Navigate to="/" replace />} />
    </Routes>
  );
}

type ScreenName =
  | 'home'
  | 'security'
  | 'appearance'
  | 'practice'
  | 'practice-history'
  | 'poster'
  | 'settings'
  | 'email-words'
  | 'practices'
  | 'people'
  | 'team'
  | 'team-history'
  | 'visits'
  | 'checks'
  | 'stops'
  | 'public-page'
  | 'directory'
  | 'calls'
  | 'duplicates'
  | 'duplicate'
  | 'prepare'
  | 'corrected'
  | 'another'
  | 'needs-you'
  | 'needs-calls'
  | 'map'
  | 'requests'
  | 'finished'
  | 'request'
  | 'paper-form'
  | SupportScreen;

const isOfSupport = (screen: ScreenName): screen is SupportScreen => screen.startsWith('support');

/** Every time on the screens is in the time zone of the practice. */
function Start({ screen }: { screen: ScreenName }) {
  const found = useSession();
  const { forgetFailure } = found.mode;
  const { forgetFailure: forgetPaletteFailure } = found.palette;
  // It has been read once somebody goes on to another page.
  useEffect(() => forgetFailure, [screen, forgetFailure]);
  const { pack, request } = useParams();
  const isSignedOut = found.session === 'signed-out';
  const isAtRequest = !isSignedOut && (request !== undefined || pack !== undefined);
  useEffect(() => {
    if (!isAtRequest) {
      forgetOpenedPage();
    }
  }, [isAtRequest]);
  const isAtList =
    !isSignedOut && (screen === 'map' || screen === 'requests' || screen === 'finished');
  const { email, practice } = found;
  useEffect(() => {
    if (email) {
      keepNotesOnlyOf(practice, email);
      keepSearchOnlyOf(practice, email);
    }
  }, [practice, email]);
  useEffect(() => {
    // By "Sign out", or because the session has ended by itself: whoever signs in next begins without words.
    if (isSignedOut) {
      forgetSearch();
      forgetMap();
      forgetFocus();
    }
  }, [isSignedOut]);
  const isPlaceKept = isAtRequest || isAtList;
  useEffect(() => {
    if (!isPlaceKept) {
      forgetPlace();
    }
  }, [isPlaceKept]);
  // A task leads to a Request, its form or an Old Practice, and from there back to the same list.
  const isTaskKept =
    isAtRequest || (!isSignedOut && ['needs-you', 'needs-calls', 'directory'].includes(screen));
  useEffect(() => {
    if (!isTaskKept) {
      forgetTask();
    }
  }, [isTaskKept]);
  // A new Request can begin at the Map, and the form leads back to it.
  const isMapKept = isPlaceKept || (!isSignedOut && screen === 'prepare');
  useEffect(() => {
    if (!isMapKept) {
      forgetPanel();
    }
  }, [isMapKept]);
  const isBesideMap = screen === 'map';
  useEffect(() => {
    if (isAtRequest && !isBesideMap) {
      forgetPanelOfOthers({ request, pack });
    }
  }, [isAtRequest, isBesideMap, request, pack]);
  useEffect(() => forgetPaletteFailure, [screen, forgetPaletteFailure]);
  const { leftPage } = found.help;
  useEffect(() => leftPage, [screen, leftPage]);
  const navigate = useNavigate();
  const { help, forget, leave } = found.help;
  // Never on to a page with the same address, because that would be the one of all practices.
  const toPractices = () => {
    void navigate('/practices', { replace: true });
  };
  const goOn = () => {
    forget();
    toPractices();
  };
  const leaveNow = () => {
    void leave().then((hasLeft) => {
      if (hasLeft) {
        toPractices();
      }
    });
  };
  const shown = help?.state === 'over' ? undefined : help;
  return (
    <TimeZone value={found.timeZone}>
      <Helping value={shown?.name}>
        {shown && (
          <HelpBar
            name={shown.name}
            isOver={shown.state === 'kept'}
            isPrinted={screen !== 'poster'}
            leaving={found.help.leaving}
            onLeave={leaveNow}
            onLeft={goOn}
          />
        )}
        <NewRequestsStopped value={found.areNewRequestsStopped}>
          <Screen screen={screen} found={found} onLeft={goOn} />
        </NewRequestsStopped>
      </Helping>
    </TimeZone>
  );
}

interface ScreenProps {
  screen: ScreenName;
  found: ReturnType<typeof useSession>;
  /** The Super Admin goes on without the practice that this tab acted in. */
  onLeft: () => void;
}

/** What is shown depends only on what the server says, never on where the browser has been. */
function Screen({ screen, found, onLeft }: ScreenProps) {
  const { t, i18n } = useTranslation();
  const { request } = useParams();
  const { session, isPracticeAdmin, practice, problem, endsAt } = found;
  const { askNow, changeTimeZone, mode, palette } = found;
  const signedOut = () => {
    forgetNotes();
    found.signedOut();
  };
  const { help } = found.help;
  // Acting in a practice, the Super Admin has the pages of its Practice Admin about settings and
  // accounts, and no other. "practice" stays empty then, because it opens those about Requests.
  const isSuperAdmin = found.isSuperAdmin && !help;
  const managed = help?.practice ?? (isPracticeAdmin ? practice : undefined);
  const checkAgain = help ? found.help.refused : found.checkAgain;
  const navigate = useNavigate();
  // Kept here, because the page of the passkeys is gone once its session has ended.
  const [unsure, setUnsure] = useState(false);
  /** What the checklist says about it. The section below it finds out. */
  const [publicPage, setPublicPage] = useState<{ practice: string; isOn: boolean }>();
  /** Somebody wanted this computer remembered, and the settings don't allow it for them. */
  const [isForgotten, setForgotten] = useState(false);
  // It has been read once somebody goes on to another page.
  useEffect(
    () => () => {
      setForgotten(false);
    },
    [screen],
  );
  const time = endsAt && timeOf(endsAt, i18n.language, found.timeZone);
  const news = [
    ...(problem ? [t('status.problem')] : []),
    ...(time ? [t('session.warning', { time })] : []),
    ...(isForgotten && session === 'signed-in' ? [t('signIn.notRemembered')] : []),
    ...(mode.hasFailed ? [t('appearance.failed')] : []),
    ...(palette.hasFailed ? [t('appearance.palette.failed')] : []),
  ];
  const status: Status =
    news.length > 0
      ? { status: news.join(' '), statusKind: 'problem' }
      : { status: session === 'checking' ? t('status.checking') : undefined };
  switch (session) {
    case 'checking':
      return <Page key={session} title={t('product')} {...status} />;
    case 'signed-out':
      return (
        <Page
          key={session}
          title={t('signIn.title')}
          {...(unsure && !status.status
            ? { status: t('passkeys.maybeOldWayEnded'), statusKind: 'problem' }
            : status)}
        >
          <SignInForm
            onSignedIn={(notRemembered) => {
              setUnsure(false);
              setForgotten(notRemembered);
              checkAgain();
            }}
          />
        </Page>
      );
    case 'new-app':
      return (
        <StepPage key={session} title={t('newApp.title')} status={status}>
          {(onStep) => (
            <>
              <NewApp onStep={onStep} onChanged={checkAgain} />
              <SignOut onSignedOut={signedOut} />
            </>
          )}
        </StepPage>
      );
    case 'save-codes':
      return (
        <StepPage key={session} title={t('recovery.title')} status={status}>
          {(onStep) => (
            <>
              <FirstCodes onStep={onStep} onChanged={checkAgain} />
              <SignOut onSignedOut={signedOut} />
            </>
          )}
        </StepPage>
      );
    case 'signed-in':
      if (help?.state === 'over') {
        return (
          <Page key="over" title={t('help.overTitle')} {...status}>
            <p className="wrap-anywhere">{t('help.over', { name: help.name })}</p>
            <MainButton label={t('help.goOn')} onClick={onLeft} />
          </Page>
        );
      }
      // What can be reached is only about the own account, also when an address is typed by hand.
      if (found.isSuspended && screen !== 'security' && screen !== 'appearance') {
        return (
          <Page key="suspended" title={t('suspended.title')} {...status}>
            <Suspended onSignedOut={signedOut} />
          </Page>
        );
      }
      if (screen === 'security' && !help) {
        return (
          <Security
            email={found.email}
            isSuspended={found.isSuspended}
            isSuperAdmin={isSuperAdmin}
            status={status}
            onSessionChanged={checkAgain}
            onSessionRenewed={askNow}
            onUnsure={setUnsure}
          />
        );
      }
      if (screen === 'appearance' && !help) {
        return (
          <Page key="appearance" title={t('appearance.title')} {...status}>
            <ModeChoice mode={mode.shown} onChoose={mode.choose} />
            <hr className="border-line" />
            <PaletteChoice
              choice={palette.shown}
              start={palette.start}
              hasPractice={practice !== undefined}
              onChoose={palette.choose}
            />
            <Link to="/" className={LINK}>
              {t('security.toHome')}
            </Link>
          </Page>
        );
      }
      if (screen === 'practice' && managed) {
        return (
          <Page key="practice" title={t('settings.title')} {...status}>
            <PracticeSettings
              isPublicPageOn={publicPage?.practice === managed ? publicPage.isOn : undefined}
              publicPage={(round) => (
                <PublicPagePart
                  practice={managed}
                  isHelping={help !== undefined}
                  round={round}
                  onKnown={setPublicPage}
                  onSessionChanged={checkAgain}
                />
              )}
              // Nothing that was typed for one practice stays for the next.
              key={help?.entry ?? managed}
              practice={managed}
              {...(help && { helped: help.isSuspended ? 'suspended' : 'active' })}
              onTimeZone={changeTimeZone}
              onSaved={askNow}
              onSessionChanged={checkAgain}
            />
            <Link to="/practice/history" className={LINK}>
              {t('changes.detailsTitle')}
            </Link>
            <Link to="/" className={LINK}>
              {t('security.toHome')}
            </Link>
          </Page>
        );
      }
      if (screen === 'poster' && managed) {
        return (
          <Page key="poster" isPoster title={t('publicPage.posterTitle')} {...status}>
            <Poster key={managed} practice={managed} onSessionChanged={checkAgain} />
            <Link to="/practice" className={`${LINK} print:hidden`}>
              {t('publicPage.toSettings')}
            </Link>
          </Page>
        );
      }
      if ((screen === 'practice-history' || screen === 'team-history') && managed) {
        const isOfPeople = screen === 'team-history';
        return (
          <Page
            key={screen}
            title={t(isOfPeople ? 'changes.peopleTitle' : 'changes.detailsTitle')}
            {...status}
          >
            <ChangeList
              key={help?.entry ?? managed}
              practice={managed}
              of={isOfPeople ? 'people' : 'details'}
              onSessionChanged={checkAgain}
            />
            <Link to={isOfPeople ? '/people' : '/practice'} className={LINK}>
              {t(isOfPeople ? 'invite.toList' : 'changes.toDetails')}
            </Link>
          </Page>
        );
      }
      if (screen === 'settings' && (isSuperAdmin || managed) && found.email) {
        return (
          <Page
            key="settings"
            title={t(isSuperAdmin ? 'limits.titleAll' : 'limits.title')}
            {...status}
          >
            <SettingsList
              // What somebody typed never stays for whoever signs in after them.
              key={`${help?.entry ?? practice ?? ''} ${found.email}`}
              {...(managed && { practice: managed })}
              email={found.email}
              onSaved={askNow}
              onSessionChanged={checkAgain}
            />
            <Link to="/" className={LINK}>
              {t('security.toHome')}
            </Link>
          </Page>
        );
      }
      if (screen === 'email-words' && isSuperAdmin && found.email) {
        return (
          <Page key="email-words" title={t('emailWords.title')} {...status}>
            <EmailList key={found.email} email={found.email} onSessionChanged={checkAgain} />
            <Link to="/" className={LINK}>
              {t('security.toHome')}
            </Link>
          </Page>
        );
      }
      if (screen === 'team' && managed) {
        return (
          <PeopleOf
            key={help?.entry ?? managed}
            place={{ practice: managed, own: true }}
            isHelping={help !== undefined}
            status={status}
            onSessionChanged={checkAgain}
          />
        );
      }
      if (screen === 'directory' && practice && found.email) {
        return (
          <OldPractices
            // What somebody typed never stays for whoever signs in after them.
            key={`${practice} ${found.email}`}
            practice={practice}
            email={found.email}
            status={status}
            onSessionChanged={checkAgain}
          />
        );
      }
      if (
        (screen === 'prepare' || screen === 'corrected' || screen === 'another') &&
        practice &&
        found.email
      ) {
        return (
          <Prepare
            way={screen}
            // As above.
            key={`${practice} ${found.email}`}
            practice={practice}
            email={found.email}
            status={status}
            onSessionChanged={checkAgain}
          />
        );
      }
      if ((screen === 'needs-you' || screen === 'needs-calls') && practice && found.email) {
        return (
          <NeedsYouPage
            // As above.
            key={`${practice} ${found.email}`}
            isCalls={screen === 'needs-calls'}
            practice={practice}
            email={found.email}
            status={status}
            onSessionChanged={checkAgain}
          />
        );
      }
      if (screen === 'map' && practice && found.email) {
        return (
          <RequestMapPage
            // As above.
            key={`${practice} ${found.email}`}
            practice={practice}
            email={found.email}
            isPracticeAdmin={isPracticeAdmin}
            status={status}
            onSessionChanged={checkAgain}
          />
        );
      }
      if ((screen === 'requests' || screen === 'finished') && practice && found.email) {
        return (
          <AllRequests
            // As above, and each list begins again.
            key={`${screen} ${practice} ${found.email}`}
            list={screen === 'requests' ? 'OPEN' : 'FINISHED'}
            practice={practice}
            email={found.email}
            status={status}
            onSessionChanged={checkAgain}
          />
        );
      }
      if (screen === 'request' && practice && found.email) {
        return (
          <OneRequest
            // As above.
            key={`${practice} ${found.email}`}
            practice={practice}
            email={found.email}
            isPracticeAdmin={isPracticeAdmin}
            status={status}
            onSessionChanged={checkAgain}
          />
        );
      }
      if (screen === 'paper-form' && practice && request && found.email) {
        return (
          <Page
            // As above, and each form is a page of its own.
            key={`${practice} ${found.email} ${request}`}
            isPoster
            title={t('paper.pageTitle')}
            {...status}
          >
            <PaperPrint
              practice={practice}
              request={request}
              email={found.email}
              onSessionChanged={checkAgain}
            />
          </Page>
        );
      }
      if (screen === 'practices' && isSuperAdmin) {
        return (
          <Practices
            status={status}
            onSessionChanged={checkAgain}
            onHelp={(entry, name) => {
              void navigate('/');
              found.help.begin(entry, name);
            }}
          />
        );
      }
      if (screen === 'visits' && isSuperAdmin) {
        return (
          <Page key="visits" title={t('help.logTitle')} {...status}>
            <VisitList onSessionChanged={checkAgain} />
            <Link to="/" className={LINK}>
              {t('security.toHome')}
            </Link>
          </Page>
        );
      }
      if (isOfSupport(screen) && isSuperAdmin) {
        // The page stays, because "not found" can also be about the one Request.
        return <Support screen={screen} status={status} onSessionChanged={askNow} />;
      }
      if (screen === 'people' && isSuperAdmin) {
        return <People status={status} onSessionChanged={checkAgain} />;
      }
      if (screen === 'checks' && isSuperAdmin) {
        return <Checks status={status} onSessionChanged={checkAgain} />;
      }
      if (screen === 'stops' && isSuperAdmin) {
        return <Stops status={status} onSessionChanged={checkAgain} />;
      }
      if (screen === 'public-page' && isSuperAdmin) {
        return <PublicPageOfPractice status={status} onSessionChanged={checkAgain} />;
      }
      if (screen === 'calls' && isSuperAdmin && found.email) {
        return (
          <Page key="calls" title={t('call.title')} {...status}>
            <ChangesOfPractices email={found.email} onSessionChanged={checkAgain} />
            <CallsOfPractices email={found.email} onSessionChanged={checkAgain} />
            <Link to="/" className={LINK}>
              {t('security.toHome')}
            </Link>
          </Page>
        );
      }
      if (screen === 'duplicates' && isSuperAdmin) {
        return <Duplicates status={status} onSessionChanged={checkAgain} />;
      }
      if (screen === 'duplicate' && isSuperAdmin && found.email) {
        return <Duplicate email={found.email} status={status} onSessionChanged={checkAgain} />;
      }
      return (
        <Page key="home" title={t('home.title')} {...status}>
          {isSuperAdmin ? (
            <>
              <Link to="/practices" className={LINK}>
                {t('practices.title')}
              </Link>
              <Link to="/old-practice-calls" className={LINK}>
                {t('call.title')}
              </Link>
              <Link to="/duplicates" className={LINK}>
                {t('duplicates.title')}
              </Link>
              <Link to="/settings" className={LINK}>
                {t('limits.titleAll')}
              </Link>
              <Link to="/email-words" className={LINK}>
                {t('emailWords.title')}
              </Link>
              <Link to="/support" className={LINK}>
                {t('support.title')}
              </Link>
              <Link to="/practice-help" className={LINK}>
                {t('help.logTitle')}
              </Link>
            </>
          ) : (
            // Another one after signing in as somebody else in another tab: never with the earlier name.
            practice && (
              <OwnPractice key={practice} practice={practice} onSessionChanged={checkAgain} />
            )
          )}
          {practice && (
            <>
              <NoNewRequests />
              <Link to={EVERYTHING} className={LINK}>
                {t('needsYou.title')}
              </Link>
              <Link to="/map" className={LINK}>
                {t('map.title')}
              </Link>
              <Link to="/requests" className={LINK}>
                {t('requests.title')}
              </Link>
              {!found.areNewRequestsStopped && (
                <Link to="/prepare" className={LINK}>
                  {t('requests.start')}
                </Link>
              )}
              <Link to="/old-practices" className={LINK}>
                {t('directory.title')}
              </Link>
            </>
          )}
          {help && <p>{t('help.about')}</p>}
          {managed && (
            <>
              <Link to="/practice" className={LINK}>
                {t('settings.title')}
              </Link>
              <Link to="/settings" className={LINK}>
                {t('limits.title')}
              </Link>
              <Link to="/people" className={LINK}>
                {t('people.title')}
              </Link>
            </>
          )}
          {!help && (
            <>
              <Link to="/security" className={LINK}>
                {t('home.security')}
              </Link>
              <Link to="/appearance" className={LINK}>
                {t('appearance.title')}
              </Link>
            </>
          )}
          <SignOut onSignedOut={signedOut} />
        </Page>
      );
  }
}

interface StepPageProps {
  title: string;
  status: Status;
  children: (onStep: (step: string) => void) => ReactNode;
}

/** A page that tells when what it shows changes under the same title. */
function StepPage({ title, status, children }: StepPageProps) {
  const [step, setStep] = useState('start');
  return (
    <Page title={title} step={step} {...status}>
      {children(setStep)}
    </Page>
  );
}

interface SignedInProps {
  status: Status;
  onSessionChanged: () => void;
}

/** The list of practices, and the form for a new one. */
function Practices(
  props: SignedInProps & {
    /** The Super Admin acts in this practice now. */
    onHelp: (entry: string, name: string) => void;
  },
) {
  const { status, onSessionChanged, onHelp } = props;
  const { t } = useTranslation();
  const [adding, setAdding] = useState(false);
  const [news, setNews] = useState<string>();
  const backToList = (text?: string) => {
    setAdding(false);
    setNews(text);
  };
  if (adding) {
    return (
      <Page key="new" title={t('newPractice.title')} {...status}>
        <NewPracticeForm
          onCreated={(name) => {
            backToList(t('practices.created', { name }));
          }}
          onCreatedEarlier={(name) => {
            backToList(t('practices.createdEarlier', { name }));
          }}
          onSessionChanged={onSessionChanged}
          onBack={() => {
            backToList();
          }}
        />
      </Page>
    );
  }
  return (
    <Page key="list" title={t('practices.title')} {...(status.status ? status : { status: news })}>
      <PracticeList
        onAdd={() => {
          setAdding(true);
        }}
        onHelp={onHelp}
        onSessionChanged={onSessionChanged}
      />
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </Page>
  );
}

interface OldPracticesProps extends SignedInProps {
  practice: string;
  email: string;
}

/** The search in the Directory, and the entry that was found or added. */
function OldPractices({ practice, email, status, onSessionChanged }: OldPracticesProps) {
  const { t } = useTranslation();
  const [searched, setSearched] = useState('');
  const location = useLocation();
  const { pathname } = location;
  const start = location.state as DirectoryStart | null;
  const [chosen, setChosen] = useState<{ entry: OldPractice; isNew: boolean } | undefined>(() =>
    start?.practice === practice && start.email === email
      ? { entry: start.entry, isNew: false }
      : undefined,
  );
  const navigate = useNavigate();
  useEffect(() => {
    if (start) {
      // So that neither a reload nor whoever signs in next finds it.
      void navigate(pathname, { replace: true, state: null });
    }
  }, [start, pathname, navigate]);
  if (chosen) {
    return (
      <OldPracticePage
        // Nothing of one stays on the page of another.
        key={chosen.entry.id}
        {...chosen}
        practice={practice}
        email={email}
        status={status}
        onOther={(entry) => {
          setChosen({ entry, isNew: false });
        }}
        onBack={() => {
          setChosen(undefined);
        }}
        onSessionChanged={onSessionChanged}
      />
    );
  }
  return (
    <OldPracticeSteps
      practice={practice}
      email={email}
      status={status}
      searched={searched}
      onSearched={setSearched}
      onChosen={(entry, isNew) => {
        setChosen({ entry, isNew });
      }}
      onSessionChanged={onSessionChanged}
    >
      <WaitingChanges
        practice={practice}
        onChoose={(entry) => {
          setChosen({ entry, isNew: false });
        }}
        onSessionChanged={onSessionChanged}
      />
      <WaitingCalls
        practice={practice}
        onChoose={(entry) => {
          setChosen({ entry, isNew: false });
        }}
        onSessionChanged={onSessionChanged}
      />
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </OldPracticeSteps>
  );
}

/** Nothing of one practice stays on the page of another. */
function Checks({ status, onSessionChanged }: SignedInProps) {
  const { t } = useTranslation();
  const { practice = '' } = useParams();
  return (
    <Page key="checks" title={t('checks.pageTitle')} {...status}>
      <p className="text-sm text-soft">{t('checks.whileSuspended')}</p>
      <PracticeChecks key={practice} practice={practice} onSessionChanged={onSessionChanged} />
      <Link to="/practices" className={LINK}>
        {t('people.toPractices')}
      </Link>
    </Page>
  );
}

/** As above. */
function People(props: SignedInProps) {
  const { practice = '' } = useParams();
  return <PeopleOf key={practice} place={{ practice, own: false }} {...props} />;
}

type OpenPerson =
  | { what: 'new' }
  | { what: 'invitation'; person: Person }
  | { what: 'reset'; person: Person }
  | { what: 'person' | 'staff' | 'remove'; person: Person; isYou: boolean };

/** The people of one practice, a new invitation, one that was sent before, or somebody in it. */
function PeopleOf(
  props: SignedInProps & {
    place: Place;
    /** Whether the Super Admin acts in the practice. */
    isHelping?: boolean;
  },
) {
  const { place, isHelping = false, status, onSessionChanged } = props;
  const { t } = useTranslation();
  const { practice, own } = place;
  const resetDone = useResetDone();
  const [open, setOpen] = useState<OpenPerson>();
  const [news, setNews] = useState<string>();
  const backToList = (text?: string) => {
    setOpen(undefined);
    setNews(text);
  };
  const ways = {
    onSessionChanged,
    onBack: () => {
      backToList();
    },
  };
  const onSent = (email: string) => {
    backToList(t('people.sent', { email }));
  };
  if (open?.what === 'new') {
    return (
      <Page key="new" title={t(own ? 'team.inviteTitle' : 'invite.title')} {...status}>
        <InviteForm place={place} onSent={onSent} {...ways} />
      </Page>
    );
  }
  if (open?.what === 'invitation') {
    return (
      <Page key="invitation" title={t('invitation.title')} {...status}>
        <InvitationForm
          place={place}
          invitation={open.person}
          onSent={onSent}
          onCancelled={() => {
            backToList(t('people.cancelled', { name: open.person.name }));
          }}
          {...ways}
        />
      </Page>
    );
  }
  if (open?.what === 'reset') {
    const { person } = open;
    // Only the Super Admin comes here with one, and the call comes first in either list.
    const isAfterCall = !own || person.resetNeedsCall;
    const about = {
      ...ways,
      onDone: (now: Person) => {
        backToList(resetDone(now, own));
      },
    };
    return (
      <Page
        key="reset"
        title={t(
          isAfterCall ? 'reset.titleCall' : isReset(person) ? 'reset.titleAgain' : 'reset.title',
        )}
        {...status}
      >
        {isAfterCall ? (
          <PracticeAdminReset
            practice={practice}
            person={person.id}
            isHelping={isHelping}
            {...about}
          />
        ) : (
          <ResetForm place={place} person={person} {...about} />
        )}
      </Page>
    );
  }
  if (open) {
    const { person, isYou } = open;
    const name = person.name ?? person.email;
    // Whoever changed the own role, or left, may see something else now.
    const done = (text: string) => {
      if (isYou) {
        onSessionChanged();
      } else {
        backToList(text);
      }
    };
    const about = { practice, person, isYou, onSessionChanged };
    if (open.what === 'staff') {
      return (
        <Page key="staff" title={t('team.staffTitleYou')} {...status}>
          <StaffForm {...about} onChanged={onSessionChanged} onBack={ways.onBack} />
        </Page>
      );
    }
    return open.what === 'person' ? (
      <Page key="person" title={t('team.personTitle')} {...status}>
        <PersonForm
          {...about}
          isHelping={isHelping}
          onChanged={(role) => {
            done(t(`team.changed.${role}`, { name }));
          }}
          onStaff={() => {
            setOpen({ what: 'staff', person, isYou });
          }}
          onReset={() => {
            setOpen({ what: 'reset', person });
          }}
          onRemove={() => {
            setOpen({ what: 'remove', person, isYou });
          }}
          onBack={ways.onBack}
        />
      </Page>
    ) : (
      <Page key="remove" title={t(isYou ? 'team.removeTitleYou' : 'team.removeTitle')} {...status}>
        <RemoveForm
          {...about}
          onRemoved={() => {
            done(t('team.removed', { name }));
          }}
          onBack={ways.onBack}
        />
      </Page>
    );
  }
  return (
    <Page key="list" title={t('people.title')} {...(status.status ? status : { status: news })}>
      <PeopleList
        place={place}
        onInvite={() => {
          setOpen({ what: 'new' });
        }}
        onOpen={(person, isYou) => {
          if (!belongs(person)) {
            setOpen({ what: 'invitation', person });
          } else {
            setOpen(own ? { what: 'person', person, isYou } : { what: 'reset', person });
          }
        }}
        onSessionChanged={onSessionChanged}
      />
      {own && (
        <Link to="/people/history" className={LINK}>
          {t('changes.peopleTitle')}
        </Link>
      )}
      <Link to={own ? '/' : '/practices'} className={LINK}>
        {t(own ? 'security.toHome' : 'people.toPractices')}
      </Link>
    </Page>
  );
}

interface SecurityProps extends SignedInProps {
  email: string | undefined;
  isSuperAdmin: boolean;
  /** Then no other page leads to the colours. */
  isSuspended: boolean;
  onSessionRenewed: () => void;
  onUnsure: (unsure: boolean) => void;
}

function Security(props: SecurityProps) {
  const { email, isSuperAdmin, status, onSessionChanged, onSessionRenewed, onUnsure } = props;
  const { t } = useTranslation();
  const [made, setMade] = useState<NewCodes>();
  const [changing, setChanging] = useState(false);
  const [ended, setEnded] = useState<'done' | 'replaced' | 'password'>();
  if (changing) {
    return (
      <Page key="password" title={t('newPassword.title')} {...status}>
        <ChangePassword
          email={email}
          onChanged={() => {
            setChanging(false);
            setEnded('password');
          }}
          onSessionChanged={onSessionChanged}
          onBack={() => {
            setChanging(false);
          }}
        />
      </Page>
    );
  }
  if (made) {
    return (
      <Page key="codes" title={t('recovery.title')} {...status}>
        <SaveCodes
          made={made}
          earlierGone
          onEnd={(result) => {
            if (result === 'session-changed') {
              onSessionChanged();
            } else {
              setMade(undefined);
              setEnded(result === 'saved' ? 'done' : result);
            }
          }}
        />
      </Page>
    );
  }
  const texts = {
    done: t('recovery.done'),
    replaced: t('recovery.replaced'),
    password: t('newPassword.done'),
  };
  const done: Status = ended
    ? { status: texts[ended], statusKind: ended === 'replaced' ? 'problem' : 'neutral' }
    : {};
  const ofPassword = (
    <>
      <TextButton
        label={t('newPassword.open')}
        onClick={() => {
          setEnded(undefined);
          setChanging(true);
        }}
      />
      <hr className="border-line" />
      <RenewCodes
        onMade={(codes) => {
          setEnded(undefined);
          setMade(codes);
        }}
        onSessionChanged={onSessionChanged}
      />
      <hr className="border-line" />
      <ForgetComputers onSessionChanged={onSessionChanged} />
    </>
  );
  if (isSuperAdmin) {
    return (
      <PasskeySecurity
        status={status}
        earlier={done}
        onSessionChanged={onSessionChanged}
        onSessionRenewed={onSessionRenewed}
        onUnsure={onUnsure}
      >
        {ofPassword}
      </PasskeySecurity>
    );
  }
  return (
    <Page key="security" title={t('security.title')} {...(status.status ? status : done)}>
      {ofPassword}
      {props.isSuspended && (
        <Link to="/appearance" className={LINK}>
          {t('appearance.title')}
        </Link>
      )}
      <Link to="/" className={LINK}>
        {t('security.toHome')}
      </Link>
    </Page>
  );
}

/** The part of the link after "#" is a secret, so it leaves the address and the history at once. */
function SetUp({ address, origin }: { address: string; origin: Origin }) {
  const { hash } = useLocation();
  const navigate = useNavigate();
  const [token, setToken] = useState(hash.slice(1));
  // Whoever comes with a link may be somebody else than the last person here.
  useLayoutEffect(() => {
    showPalette(LAVENDER);
  }, []);
  // Another link, opened in the same tab.
  if (hash.length > 1 && hash.slice(1) !== token) {
    setToken(hash.slice(1));
  }
  useEffect(() => {
    if (hash) {
      void navigate(address, { replace: true });
    }
  }, [hash, navigate, address]);
  return (
    <SetUpPage
      key={token}
      origin={origin}
      token={token}
      onDone={() => void navigate('/', { replace: true })}
    />
  );
}
