package com.filesacross.server.access;

import com.filesacross.core.gate.Work;
import com.filesacross.server.testing.TwoPractices.Practice;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Every endpoint, written by hand. {@link EndpointTest} finds the real ones by itself and fails
 * when this list differs. {@link AccessTest} tries each one with every role and condition (Q-2),
 * and {@link SeparationTest} from the wrong practice (Q-1).
 */
public final class EndpointRegistry {

  /**
   * @param work what the condition of a practice does to it, from the table in AD-4
   */
  record Entry(
      String method,
      String path,
      SignIn signIn,
      List<String> roles,
      Work work,
      Separation separation) {

    /** What the code can be compared with. */
    Entry withoutSeparation() {
      return new Entry(method, path, signIn, roles, work, null);
    }
  }

  /** How an endpoint is tried with something of another practice. */
  sealed interface Separation {}

  /** The request can't name anything that is stored: no ID in its path, query or body. */
  record NamesNothing() implements Separation {}

  /**
   * @param field in the body, or in the path between braces
   * @param valueIn finds what a request for something of this practice would hold there
   */
  record Id(String field, Function<Practice, Object> valueIn) {}

  /**
   * The request names something by its ID.
   *
   * @param answer for something that doesn't exist. It is 404 unless there is a reason, which
   *     stands beside the entry
   */
  record Names(List<Id> ids, int answer) implements Separation {}

  /** Fields of a body that name nothing stored. Any other field must be one of the IDs. */
  static final Set<String> NO_IDS =
      Set.of(
          "abn",
          "address",
          "body",
          "answer",
          "appointment",
          "approved",
          "attestation",
          "authenticatorData",
          "authority",
          "called",
          "checksum",
          "choice",
          "clientData",
          "code",
          "codesSent",
          "colour",
          "confirmed",
          "credential",
          "dateOfBirth",
          "day",
          "device",
          "email",
          "endsOldWay",
          "fingerprint",
          "helper",
          "kind",
          "knownBefore",
          "list",
          "listed",
          "listing",
          "lockedAt",
          "message",
          "method",
          "mode",
          "modified",
          "moves",
          "name",
          "newPassword",
          "noPalette",
          "note",
          "number",
          "numberCalled",
          "oldEmail",
          "open",
          "openedBy",
          "openWork",
          "packVersion",
          "palette",
          "password",
          "phone",
          "practiceAdminConfirmed",
          "pressedBy",
          "previousName",
          "problem",
          "reason",
          "recoveryCode",
          "recordedBy",
          "reference",
          "registerName",
          "remember",
          "reopen",
          "replyInboxConfirmed",
          "resetsDone",
          "role",
          "seen",
          "seenSource",
          "seenStandard",
          "seenValue",
          "seenVersion",
          "sentAt",
          "setting",
          "signature",
          "signer",
          "since",
          "size",
          "software",
          "someoneElseSigns",
          "standard",
          "state",
          "status",
          "strokes",
          "subject",
          "suburb",
          "telling",
          "template",
          "text",
          "theirs",
          "ticked",
          "timeZone",
          "timesRecorded",
          "timesSent",
          "token",
          "typedBy",
          "typedName",
          "urgent",
          "userHandle",
          "value",
          "version",
          "withdrawnBy",
          "wording",
          "words",
          "statuses",
          "rank",
          "finished",
          "rows",
          "decision",
          "onePlace",
          "until",
          // Everything typed on a public page. The ID of the form in it is made up there.
          "details",
          "shownUntil",
          "extendTo",
          "about",
          // What somebody typed and ticked about a form on paper.
          "signedOn",
          "readable",
          "signed",
          "rightForm",
          // When the last Request of a list was made.
          "beforeMadeAt");

  private static final Separation NOTHING = new NamesNothing();

  /**
   * What the Super Admin reaches while acting in a practice: its settings and accounts, and nothing
   * that leads to a Request, a Patient or a Record. {@link AccessTest} tries every endpoint and
   * expects "no" from any other, so a new one is refused until somebody writes it here.
   */
  public static final Set<String> WHILE_HELPING =
      Set.of(
          "GET /api/staff/practices/{practice}/details",
          "POST /api/staff/practices/{practice}/details",
          "GET /api/staff/practices/{practice}/details/history",
          "GET /api/staff/practices/{practice}/public-page",
          "GET /api/staff/practices/{practice}/settings",
          "POST /api/staff/practices/{practice}/settings",
          "POST /api/staff/practices/{practice}/settings/history",
          "POST /api/staff/practices/{practice}/reply-inbox",
          "POST /api/staff/practices/{practice}/reply-inbox/another-code",
          "POST /api/staff/practices/{practice}/reply-inbox/confirm",
          "POST /api/staff/practices/{practice}/reply-inbox/withdraw",
          "GET /api/staff/practices/{practice}/team",
          "GET /api/staff/practices/{practice}/team/history",
          "POST /api/staff/practices/{practice}/team/invitations",
          "DELETE /api/staff/practices/{practice}/team/invitations/{invitation}",
          "POST /api/staff/practices/{practice}/team/invitations/{invitation}/send-again",
          "DELETE /api/staff/practices/{practice}/team/people/{person}",
          "POST /api/staff/practices/{practice}/team/people/{person}/reset",
          "POST /api/staff/practices/{practice}/team/people/{person}/role",
          "GET /api/staff/practices/{practice}/people/{person}/reset",
          "POST /api/staff/practices/{practice}/people/{person}/reset",
          "POST /api/staff/practices/{practice}/people/{person}/reset/call",
          "DELETE /api/staff/practice-help",
          "POST /api/staff/practice-help/active",
          "GET /api/staff/session",
          "DELETE /api/staff/session");

  static final List<Entry> ENTRIES =
      List.of(
          // As for a new practice: only the role is proved here. What the IDs do is in
          // InvitationsTest.
          entry(
              "DELETE",
              "/api/staff/invitations/{invitation}",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("invitation", Practice::invitation)), 403)),
          entry(
              "POST",
              "/api/staff/invitations/{invitation}/send-again",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("invitation", Practice::invitation)), 403)),
          entry("POST", "/api/staff/mode", SignIn.SIGNED_IN, NOTHING),
          entry("POST", "/api/staff/new-app/finish", SignIn.CONNECTING_APP, NOTHING),
          entry("POST", "/api/staff/new-app/open", SignIn.CONNECTING_APP, NOTHING),
          entry("POST", "/api/staff/palette", SignIn.SIGNED_IN, NOTHING),
          entry("POST", "/api/staff/password", SignIn.SIGNED_IN, NOTHING),
          entry("GET", "/api/staff/practices", SignIn.SUPER_ADMIN, NOTHING),
          // This proves only that the role is checked: a person of a practice is refused before the
          // IDs are read. What the IDs do is in PracticesTest.
          entry(
              "POST",
              "/api/staff/practices",
              SignIn.SUPER_ADMIN,
              new Names(
                  List.of(
                      new Id("form", Practice::formId),
                      new Id("sharesAbnWith", practice -> List.of(practice.id()))),
                  403)),
          entry(
              "GET",
              "/api/staff/practices/{practice}",
              SignIn.PERSON_OF_PRACTICE,
              Work.OPEN,
              new Names(List.of(new Id("practice", Practice::id)), 404)),
          // Only the role is proved here. What the IDs do is in PracticeChecksTest.
          entry(
              "GET",
              "/api/staff/practices/{practice}/checks",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("practice", Practice::id)), 403)),
          // As above, in SuspensionTest.
          stopOfPractice("GET", "stops"),
          stopOfPractice("POST", "suspend", new Id("seen", Practice::stop)),
          stopOfPractice("POST", "suspend/end", new Id("stop", Practice::stop)),
          stopOfPractice("POST", "stop-new-requests", new Id("seen", Practice::stop)),
          stopOfPractice("POST", "stop-new-requests/end", new Id("stop", Practice::stop)),
          // As above, in PublicPageOfPracticeTest.
          stopOfPractice("GET", "public-page/addresses"),
          stopOfPractice("POST", "public-page/addresses"),
          changeOfPractice("GET", "public-page"),
          // All checks must count at this moment.
          new Entry(
              "POST",
              "/api/staff/practices/{practice}/public-page/on",
              SignIn.PRACTICE_ADMIN,
              List.of(),
              Work.SENDING,
              new Names(List.of(new Id("practice", Practice::id)), 404)),
          onlyForItsPracticeAdmin("POST", "public-page/off"),
          // An address is no ID, and that nobody hears whose it is, is in PublicPageTest.
          entry("POST", "/api/visitor/public-pages/open", SignIn.NONE, NOTHING),
          new Entry(
              "POST",
              "/api/visitor/public-pages/{page}/continue",
              SignIn.PAGE_VISITOR,
              List.of(),
              Work.NEW_FROM_VISITORS,
              new Names(List.of(new Id("page", Practice::publicPage)), 404)),
          new Entry(
              "POST",
              "/api/visitor/public-pages/{page}/search",
              SignIn.PAGE_VISITOR,
              List.of(),
              Work.NEW_FROM_VISITORS,
              new Names(List.of(new Id("page", Practice::publicPage)), 404)),
          // The page makes the ID of the form up, and nothing is stored with it.
          new Entry(
              "POST",
              "/api/visitor/public-pages/{page}/form",
              SignIn.PAGE_VISITOR,
              List.of(),
              Work.NEW_FROM_VISITORS,
              new Names(
                  List.of(
                      new Id("page", Practice::publicPage), new Id("form", _ -> UUID.randomUUID())),
                  404)),
          // Nor does the ID of the form name anything of somebody else there: see PageCodeTest and
          // PageSigningTest.
          ofConfirming("codes"),
          ofConfirming("codes/enter"),
          ofConfirming("signature"),
          checkOfPractice("abn"),
          checkOfPractice("listing"),
          checkOfPractice("call", new Id("practiceAdmin", Practice::practiceAdmin)),
          entry(
              "GET",
              "/api/staff/practices/{practice}/details",
              SignIn.PRACTICE_ADMIN_OR_SUPPORT,
              Work.OPEN,
              new Names(List.of(new Id("practice", Practice::id)), 404)),
          entry(
              "GET",
              "/api/staff/practices/{practice}/details/history",
              SignIn.PRACTICE_ADMIN_OR_SUPPORT,
              Work.OPEN,
              new Names(List.of(new Id("practice", Practice::id)), 404)),
          changeOfPractice("details"),
          // A practice that names a setting of the Super Admin is tried in SettingsTest.
          changeOfPractice("GET", "settings"),
          changeOfPractice("settings"),
          changeOfPractice("settings/history"),
          onlyForItsPracticeAdmin("POST", "settings/open-work"),
          // Only the role is proved here. What the ID does is in PracticeHelpTest.
          entry(
              "POST",
              "/api/staff/practices/{practice}/help",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("practice", Practice::id)), 403)),
          entry("DELETE", "/api/staff/practice-help", SignIn.SUPPORT, NOTHING),
          entry("POST", "/api/staff/practice-help/active", SignIn.SUPPORT, NOTHING),
          entry("GET", "/api/staff/practice-help/history", SignIn.SUPER_ADMIN, NOTHING),
          // Everybody but the Super Admin hears that there is no such address, before any ID is
          // read. So only the role is proved here. What the IDs do is in SupportViewTest.
          entry(
              "POST",
              "/api/staff/support/search",
              SignIn.SUPER_ADMIN,
              new Names(
                  List.of(new Id("practice", Practice::id), new Id("before", Practice::request)),
                  404)),
          entry(
              "POST",
              "/api/staff/support/requests/{request}/openings",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("request", Practice::request)), 404)),
          entry("GET", "/api/staff/support/problems", SignIn.SUPER_ADMIN, NOTHING),
          entry(
              "GET",
              "/api/staff/support/openings",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("before", Practice::historyEntry)), 404)),
          entry("GET", "/api/staff/settings", SignIn.SUPER_ADMIN, NOTHING),
          entry("POST", "/api/staff/settings", SignIn.SUPER_ADMIN, NOTHING),
          entry("POST", "/api/staff/settings/history", SignIn.SUPER_ADMIN, NOTHING),
          entry("POST", "/api/staff/settings/open-work", SignIn.SUPER_ADMIN, NOTHING),
          entry("GET", "/api/staff/email-wordings", SignIn.SUPER_ADMIN, NOTHING),
          entry("POST", "/api/staff/email-wordings", SignIn.SUPER_ADMIN, NOTHING),
          entry("POST", "/api/staff/email-wordings/preview", SignIn.SUPER_ADMIN, NOTHING),
          entry("POST", "/api/staff/email-wordings/history", SignIn.SUPER_ADMIN, NOTHING),
          // Every practice sees every entry. That no answer says who added one is in DirectoryTest.
          newWorkOfPractice("directory/search"),
          newWorkOfPractice("directory/entries/check"),
          newWorkOfPractice(
              "directory/entries",
              new Id("form", Practice::entryForm),
              new Id("shown", practice -> List.of(practice.directoryEntry()))),
          // Of an entry that another practice added, every practice sees the same. That no answer
          // says who confirmed its address is in DirectoryCallTest.
          workOfPractice(
              "GET",
              "directory/entries/{entry}",
              Work.OPEN,
              new Id("entry", Practice::directoryEntry)),
          workOfPractice(
              "GET",
              "directory/calls/waiting",
              Work.NEW,
              new Id("before", Practice::directoryCall)),
          workOfPractice(
              "POST",
              "directory/entries/{entry}/calls/check",
              Work.SENDING_AGAIN,
              new Id("entry", Practice::directoryEntry)),
          workOfPractice(
              "POST",
              "directory/entries/{entry}/calls",
              Work.SENDING_AGAIN,
              new Id("entry", Practice::directoryEntry),
              new Id("form", Practice::callForm)),
          // In the own practice, a call of the other one is tried in DirectoryCallTest.
          openWorkOfPractice(
              "POST", "directory/calls/{call}/decide", new Id("call", Practice::directoryCall)),
          workOfPractice("GET", "directory/changes/waiting", Work.NEW),
          workOfPractice(
              "POST",
              "directory/entries/{entry}/changes/check",
              Work.SENDING,
              new Id("entry", Practice::directoryEntry)),
          workOfPractice(
              "POST",
              "directory/entries/{entry}/changes",
              Work.SENDING,
              new Id("entry", Practice::directoryEntry),
              new Id("form", Practice::changeForm)),
          // In the own practice, a proposal of the other one is tried in AddressChangeTest.
          newWorkOfPractice(
              "directory/changes/{change}/decide", new Id("change", Practice::addressChange)),
          workOfPractice(
              "POST",
              "directory/changes/{change}/take-back",
              Work.OPEN,
              new Id("change", Practice::addressChange)),
          // Only the role is proved in the next four. What the IDs do is in AddressChangeTest.
          entry(
              "GET",
              "/api/staff/directory/changes/waiting",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("before", Practice::addressChange)), 403)),
          entry(
              "GET",
              "/api/staff/directory/changes/ended",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("before", Practice::addressChange)), 403)),
          changeOfAnyPractice("decide"),
          changeOfAnyPractice("reverse"),
          // Only the role is proved in the next three. What the IDs do is in DirectoryCallTest.
          entry(
              "GET",
              "/api/staff/directory/calls/waiting",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("before", Practice::directoryCall)), 403)),
          entry(
              "GET",
              "/api/staff/directory/calls",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("before", Practice::directoryCall)), 403)),
          entry(
              "POST",
              "/api/staff/directory/calls/{practice}/{call}/decide",
              SignIn.SUPER_ADMIN,
              new Names(
                  List.of(
                      new Id("practice", Practice::id), new Id("call", Practice::directoryCall)),
                  403)),
          // Only the role is proved in the next four. What the IDs do is in EntryDecisionsTest.
          entry(
              "GET",
              "/api/staff/directory/waiting",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("after", Practice::directoryEntry)), 403)),
          entry(
              "GET",
              "/api/staff/directory/waiting/{entry}",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("entry", Practice::directoryEntry)), 403)),
          waitingEntry("search"),
          waitingEntry(
              "decision",
              new Id("staying", Practice::directoryEntry),
              new Id("shown", practice -> List.of(practice.directoryEntry()))),
          // In the own practice, an ID of the other one is tried in ReplyInboxTest.
          changeOfPractice("reply-inbox", new Id("seen", Practice::replyInbox)),
          changeOfPractice("reply-inbox/another-code", new Id("inbox", Practice::replyInbox)),
          changeOfPractice("reply-inbox/confirm", new Id("inbox", Practice::replyInbox)),
          changeOfPractice("reply-inbox/withdraw", new Id("inbox", Practice::replyInbox)),
          entry(
              "POST",
              "/api/staff/practices/{practice}/invitations",
              SignIn.SUPER_ADMIN,
              new Names(
                  List.of(new Id("practice", Practice::id), new Id("form", Practice::inviteForm)),
                  403)),
          entry(
              "GET",
              "/api/staff/practices/{practice}/people",
              SignIn.SUPER_ADMIN,
              new Names(List.of(new Id("practice", Practice::id)), 403)),
          // Only the role is proved here. What the IDs do is in ResetTest.
          resetOfPracticeAdmin("GET", ""),
          resetOfPracticeAdmin("POST", ""),
          resetOfPracticeAdmin("POST", "/call"),
          // In the own practice, the IDs of the other one are tried in TeamTest and ResetTest.
          entry(
              "GET",
              "/api/staff/practices/{practice}/team",
              SignIn.PRACTICE_ADMIN_OR_SUPPORT,
              Work.OPEN,
              new Names(List.of(new Id("practice", Practice::id)), 404)),
          entry(
              "GET",
              "/api/staff/practices/{practice}/team/history",
              SignIn.PRACTICE_ADMIN_OR_SUPPORT,
              Work.OPEN,
              new Names(List.of(new Id("practice", Practice::id)), 404)),
          changeOfPractice("team/invitations", new Id("form", Practice::inviteForm)),
          changeOfPractice(
              "DELETE",
              "team/invitations/{invitation}",
              new Id("invitation", Practice::invitation)),
          changeOfPractice(
              "team/invitations/{invitation}/send-again",
              new Id("invitation", Practice::invitation)),
          changeOfPractice(
              "DELETE", "team/people/{person}", new Id("person", Practice::practiceAdmin)),
          changeOfPractice("team/people/{person}/reset", new Id("person", Practice::practiceAdmin)),
          changeOfPractice("team/people/{person}/role", new Id("person", Practice::practiceAdmin)),
          // In the own practice, a SigningPack of the other one is tried in RequestsTest.
          newWorkOfPractice(
              "signing-packs",
              new Id("form", Practice::packForm),
              new Id("oldPractices", practice -> List.of(practice.directoryEntry())),
              new Id("shown", practice -> List.of(practice.request()))),
          openWorkOfPractice(
              "POST",
              "signing-packs/{pack}/open",
              new Id("pack", Practice::signingPack),
              new Id("page", Practice::openingPage)),
          openWorkOfPractice(
              "POST",
              "signing-packs/{pack}",
              new Id("pack", Practice::signingPack),
              new Id("page", Practice::openingPage),
              new Id("oldPractices", practice -> List.of(practice.directoryEntry())),
              new Id("shown", practice -> List.of(practice.request()))),
          openWorkOfPractice(
              "POST",
              "signing-packs/{pack}/appointment",
              new Id("pack", Practice::signingPack),
              new Id("page", Practice::openingPage)),
          // In the own practice, a SigningPack of the other one is tried in SigningFormsTest.
          workOfPractice(
              "POST",
              "signing-packs/{pack}/form/code",
              Work.SHOWN_TO_VISITORS,
              new Id("pack", Practice::signingPack)),
          openWorkOfPractice(
              "GET", "signing-packs/{pack}/form", new Id("pack", Practice::signingPack)),
          // The same is tried in EmailFormTest.
          workOfPractice(
              "POST",
              "signing-packs/{pack}/form/email",
              Work.SHOWN_TO_VISITORS,
              new Id("pack", Practice::signingPack),
              new Id("seen", Practice::openForm)),
          // The same is tried in SignedFormsTest.
          openWorkOfPractice(
              "POST",
              "signing-packs/{pack}/signed-form/open",
              new Id("pack", Practice::signingPack)),
          // And in SigningForSomeoneElseTest.
          openWorkOfPractice(
              "POST", "signing-packs/{pack}/signer-check", new Id("pack", Practice::signingPack)),
          // And of all these in PaperFormTest, with a scan that the other practice really has.
          workOfPractice(
              "POST",
              "requests/{request}/paper-form/print",
              Work.SHOWN_TO_VISITORS,
              new Id("request", Practice::request)),
          openWorkOfPractice(
              "GET", "requests/{request}/paper-form", new Id("request", Practice::request)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/paper-form/files/add",
              new Id("request", Practice::request),
              new Id("press", Practice::upload)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/paper-form/files/{file}/continue",
              new Id("request", Practice::request),
              new Id("file", Practice::upload)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/paper-form/files/{file}/part",
              new Id("request", Practice::request),
              new Id("file", Practice::upload)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/paper-form/files/{file}/finish",
              new Id("request", Practice::request),
              new Id("file", Practice::upload)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/paper-form/files/{file}/remove",
              new Id("request", Practice::request),
              new Id("file", Practice::upload)),
          openWorkOfPractice(
              "POST", "requests/{request}/paper-form/look", new Id("request", Practice::request)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/paper-form/confirm",
              new Id("request", Practice::request),
              new Id("file", Practice::upload)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/paper-form/signer-check",
              new Id("request", Practice::request)),
          // And in PatientChecksTest.
          openWorkOfPractice(
              "POST", "signing-packs/{pack}/patient-check", new Id("pack", Practice::signingPack)),
          openWorkOfPractice(
              "POST",
              "signing-packs/{pack}/patient-check/withdraw",
              new Id("pack", Practice::signingPack)),
          // And in RecordDownloadTest, with a file that the other practice really has.
          openWorkOfPractice(
              "POST",
              "requests/{request}/files/{file}/download",
              new Id("request", Practice::request),
              new Id("file", Practice::upload)),
          // And in RightPatientTest, with files that the other practice really has.
          openWorkOfPractice(
              "POST",
              "requests/{request}/right-patient",
              new Id("request", Practice::request),
              new Id("newest", Practice::delivery),
              new Id("files", practice -> List.of(practice.upload())),
              new Id("blocked", practice -> List.of(practice.upload()))),
          // And in MoreFilesTest, as above. From a complete one it is work of another kind.
          workOfPractice(
              "POST",
              "requests/{request}/more-files",
              Work.SENDING_AGAIN,
              new Id("request", Practice::request),
              new Id("press", practice -> UUID.randomUUID()),
              new Id("newest", Practice::delivery)),
          // In the own practice, the IDs of the other one are tried in RequestListTest.
          openWorkOfPractice("POST", "requests/list", new Id("id", Practice::request)),
          // As above, in RequestSearchTest.
          openWorkOfPractice("POST", "requests/search", new Id("id", Practice::request)),
          openWorkOfPractice("GET", "requests/open"),
          openWorkOfPractice("GET", "requests/open/mark"),
          openWorkOfPractice(
              "POST",
              "requests/{request}/open",
              new Id("request", Practice::request),
              new Id("page", Practice::openingPage)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/history",
              new Id("request", Practice::request),
              new Id("page", Practice::openingPage),
              new Id("before", Practice::historyEntry)),
          openWorkOfPractice(
              "POST", "requests/{request}/withdraw", new Id("request", Practice::request)),
          openWorkOfPractice(
              "POST", "requests/{request}/close", new Id("request", Practice::request)),
          newWorkOfPractice("requests/{request}/reopen", new Id("request", Practice::request)),
          // Whether a practice reaches those of another one is in SendRequestTest.
          workOfPractice(
              "POST",
              "requests/{request}/send",
              Work.SENDING,
              new Id("request", Practice::request),
              new Id("staying", Practice::directoryEntry)),
          openWorkOfPractice(
              "POST", "requests/{request}/undo", new Id("request", Practice::request)),
          // And of these two in AnswerTest.
          workOfPractice(
              "POST",
              "requests/{request}/send-again",
              Work.SENDING_AGAIN,
              new Id("request", Practice::request),
              new Id("staying", Practice::directoryEntry)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/resume",
              new Id("request", Practice::request),
              new Id("answer", Practice::answer)),
          // And of these two in PauseRemindersTest.
          openWorkOfPractice(
              "POST", "requests/{request}/pause", new Id("request", Practice::request)),
          openWorkOfPractice(
              "POST", "requests/{request}/pause/end", new Id("request", Practice::request)),
          // And of these four in NeedsYouTest and CallAgainTest.
          openWorkOfPractice("GET", "needs-you"),
          openWorkOfPractice("GET", "needs-you/mark"),
          openWorkOfPractice(
              "POST", "requests/{request}/call-again", new Id("request", Practice::request)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/told",
              new Id("request", Practice::request),
              new Id("calls", practice -> List.of(practice.patientCall()))),
          // And of these three in NotesTest.
          openWorkOfPractice(
              "POST",
              "requests/{request}/notes",
              new Id("request", Practice::request),
              new Id("press", Practice::notePress)),
          openWorkOfPractice(
              "POST",
              "requests/{request}/notes/earlier",
              new Id("request", Practice::request),
              new Id("page", Practice::openingPage),
              new Id("before", Practice::note)),
          onlyForItsPracticeAdmin(
              "POST",
              "requests/{request}/notes/{note}/delete",
              new Id("request", Practice::request),
              new Id("note", Practice::note)),
          // And of this one in LinkTest.
          openWorkOfPractice(
              "POST", "requests/{request}/unlock", new Id("request", Practice::request)),
          // And of this one in ExtendLinkTest.
          openWorkOfPractice(
              "POST", "requests/{request}/extend", new Id("request", Practice::request)),
          onlyForItsPracticeAdmin(
              "GET",
              "requests/{request}/viewed-by",
              new Id("request", Practice::request),
              new Id("before", Practice::opening)),
          entry("POST", "/api/staff/recovery-codes", SignIn.SIGNED_IN, NOTHING),
          entry("POST", "/api/staff/recovery-codes/first", SignIn.SAVING_CODES, NOTHING),
          // Codes that aren't there any more were replaced by newer ones, and the app says so.
          entry(
              "POST",
              "/api/staff/recovery-codes/saved",
              SignIn.SAVING_CODES_OR_SIGNED_IN,
              new Names(List.of(new Id("set", Practice::recoveryCodes)), 409)),
          entry("GET", "/api/staff/remembered-computers", SignIn.NONE, NOTHING),
          entry("DELETE", "/api/staff/remembered-computers", SignIn.SIGNED_IN, NOTHING),
          entry("GET", "/api/staff/session", SignIn.ANY_SESSION, NOTHING),
          entry("POST", "/api/staff/session", SignIn.NONE, NOTHING),
          entry("DELETE", "/api/staff/session", SignIn.ANY_SESSION, NOTHING),
          entry("POST", "/api/staff/set-up/open", SignIn.NONE, NOTHING),
          entry("POST", "/api/staff/set-up/finish", SignIn.NONE, NOTHING),
          entry("GET", "/api/staff/status", SignIn.NONE, NOTHING),
          entry("POST", "/api/visitor/forms/open", SignIn.NONE, NOTHING),
          entry("POST", "/api/visitor/forms/from-email", SignIn.NONE, NOTHING),
          // It answers the same, whatever the browser had open.
          entry(
              "POST",
              "/api/visitor/forms/leave",
              SignIn.NONE,
              new Names(List.of(new Id("form", Practice::openForm)), 204)),
          openForm("GET", "", SignIn.SIGNER),
          openForm("POST", "/active", SignIn.SIGNER),
          openForm("POST", "/date-of-birth", SignIn.SIGNER),
          openForm("POST", "/who", SignIn.CONFIRMED_SIGNER),
          openForm("POST", "/return", SignIn.CONFIRMED_SIGNER),
          openForm("POST", "/sign", SignIn.CONFIRMED_SIGNER),
          // It says "no" for everything that this browser didn't sign.
          entry(
              "POST",
              "/api/visitor/forms/signed",
              SignIn.NONE,
              new Names(List.of(new Id("form", Practice::openForm)), 200)),
          entry("GET", "/api/visitor/status", SignIn.NONE, NOTHING),
          entry("POST", "/api/visitor/links/open", SignIn.NONE, NOTHING),
          // The body misses something. That a browser that never opened it hears nothing is in
          // LinkTest.
          link("POST", "/resume", SignIn.NONE, 400),
          // Only the token of the link says anything, and without it nothing is read. That the ID
          // must be its own is in LinkTest.
          link("POST", "/code", SignIn.NONE, 400),
          link("POST", "/enter", SignIn.NONE, 400),
          // The browser has another one open, which doesn't help.
          link("GET", "", SignIn.LINK_VISITOR, 401),
          link("POST", "/active", SignIn.LINK_VISITOR, 401),
          link("POST", "/request", SignIn.LINK_VISITOR, 401),
          link("POST", "/signed-form", SignIn.LINK_VISITOR, 401),
          link("POST", "/paper-form", SignIn.LINK_VISITOR, 401),
          // It answers the same, whatever the browser had open.
          link("POST", "/leave", SignIn.NONE, 204),
          link("POST", "/reminder", SignIn.LINK_VISITOR, 401),
          link("POST", "/answer", SignIn.LINK_VISITOR, 401, new Id("press", Practice::press)),
          // That a link doesn't reach the files of another one is in UploadTest.
          link("POST", "/files", SignIn.LINK_VISITOR, 401),
          link(
              "POST",
              "/files/add",
              SignIn.LINK_VISITOR,
              401,
              new Id("press", Practice::upload),
              new Id("replaces", Practice::upload)),
          fileOfLink("/continue", new Id("replaces", Practice::upload)),
          fileOfLink("/part"),
          fileOfLink("/finish"),
          fileOfLink("/remove"),
          // And that it doesn't reach the refused ones is in RefusedUploadTest.
          fileOfLink("/leave-out"),
          link("POST", "/files/take-back", SignIn.LINK_VISITOR, 401),
          // And that nobody answers for the file of another link is in ConfirmationTest.
          fileOfLink("/confirm"),
          fileOfLink("/ask-again"),
          link("POST", "/files/cancel", SignIn.LINK_VISITOR, 401),
          link(
              "POST",
              "/send",
              SignIn.LINK_VISITOR,
              401,
              new Id("press", Practice::upload),
              new Id("files", practice -> List.of(practice.upload())),
              new Id("confirmedFiles", practice -> List.of(practice.upload()))),
          // Only the page that made a press knows it, so nobody has the one of another practice.
          // For
          // any other, it says "no", also with a link that exists. More is in AnswerTest.
          link(
              "POST",
              "/answered",
              SignIn.NONE,
              200,
              new Id("press", practice -> UUID.randomUUID())),
          // It says "no" to everybody whose browser didn't have this link open. The second one
          // misses its body. That neither says anything about the link of somebody else is in
          // ReleaseNewsTest.
          link("POST", "/released", SignIn.RELEASED_LINK_VISITOR, 200),
          link("POST", "/invitation", SignIn.RELEASED_LINK_VISITOR, 400),
          // A Reference is no ID, and that nobody hears whose it is, is in ReferenceTest. The body
          // misses it. A press only counts, and nothing else has its ID.
          entry(
              "POST",
              "/api/visitor/references/ask",
              SignIn.NONE,
              new Names(List.of(new Id("press", Practice::openForm)), 400)),
          entry("POST", "/api/visitor/references/enter", SignIn.NONE, NOTHING),
          entry("GET", "/api/staff/passkeys", SignIn.SUPER_ADMIN, NOTHING),
          entry("POST", "/api/staff/passkeys", SignIn.SUPER_ADMIN, NOTHING),
          entry("POST", "/api/staff/passkeys/new", SignIn.SUPER_ADMIN, NOTHING),
          // Nobody of a practice has a passkey, so only the role is proved here. What the IDs do is
          // in PasskeysTest.
          passkeyOfSuperAdmin("/confirmation"),
          passkeyOfSuperAdmin("/{passkey}/first-use/question"),
          passkeyOfSuperAdmin("/{passkey}/first-use"),
          passkeyOfSuperAdmin("/{passkey}/remove"),
          entry("POST", "/api/staff/session/passkey/question", SignIn.NONE, NOTHING),
          entry("POST", "/api/staff/session/passkey", SignIn.NONE, NOTHING),
          entry("POST", "/api/staff/set-up/passkeys/new", SignIn.NONE, NOTHING),
          entry("POST", "/api/staff/set-up/passkeys", SignIn.NONE, NOTHING),
          // Without the link of the private command, everything gets its one answer.
          passkeyWithLink("/question"),
          passkeyWithLink(""));

  private EndpointRegistry() {}

  private static Entry entry(String method, String path, SignIn signIn, Separation separation) {
    return new Entry(method, path, signIn, List.of(), Work.NOT_OF_A_PRACTICE, separation);
  }

  private static Entry entry(
      String method, String path, SignIn signIn, Work work, Separation separation) {
    return new Entry(method, path, signIn, List.of(), work, separation);
  }

  private static Entry passkeyOfSuperAdmin(String path) {
    return entry(
        "POST",
        "/api/staff/passkeys" + path,
        SignIn.SUPER_ADMIN,
        new Names(List.of(new Id("passkey", Practice::id)), 403));
  }

  private static Entry passkeyWithLink(String path) {
    return entry(
        "POST",
        "/api/staff/set-up/passkeys/first-use" + path,
        SignIn.NONE,
        new Names(List.of(new Id("passkey", Practice::id)), 403));
  }

  /** What confirms the address on the form of a public page. */
  private static Entry ofConfirming(String what) {
    return new Entry(
        "POST",
        "/api/visitor/public-pages/{page}/" + what,
        SignIn.PAGE_VISITOR,
        List.of(),
        Work.NEW_FROM_VISITORS,
        new Names(
            List.of(new Id("page", Practice::publicPage), new Id("form", _ -> UUID.randomUUID())),
            404));
  }

  private static Entry checkOfPractice(String path, Id... more) {
    var ids = new ArrayList<>(List.of(new Id("practice", Practice::id)));
    ids.addAll(List.of(more));
    return entry(
        "POST",
        "/api/staff/practices/{practice}/checks/" + path,
        SignIn.SUPER_ADMIN,
        new Names(ids, 403));
  }

  private static Entry stopOfPractice(String method, String path, Id... others) {
    var ids = new ArrayList<>(List.of(new Id("practice", Practice::id)));
    ids.addAll(List.of(others));
    return entry(
        method, "/api/staff/practices/{practice}/" + path, SignIn.SUPER_ADMIN, new Names(ids, 403));
  }

  private static Entry changeOfAnyPractice(String path) {
    return entry(
        "POST",
        "/api/staff/directory/changes/{practice}/{change}/" + path,
        SignIn.SUPER_ADMIN,
        new Names(
            List.of(new Id("practice", Practice::id), new Id("change", Practice::addressChange)),
            403));
  }

  private static Entry waitingEntry(String path, Id... others) {
    var ids = new ArrayList<>(List.of(new Id("entry", Practice::directoryEntry)));
    ids.addAll(List.of(others));
    return entry(
        "POST",
        "/api/staff/directory/waiting/{entry}/" + path,
        SignIn.SUPER_ADMIN,
        new Names(ids, 403));
  }

  private static Entry resetOfPracticeAdmin(String method, String path) {
    return entry(
        method,
        "/api/staff/practices/{practice}/people/{person}/reset" + path,
        SignIn.SUPER_ADMIN_OR_SUPPORT,
        new Names(
            List.of(new Id("practice", Practice::id), new Id("person", Practice::practiceAdmin)),
            403));
  }

  /**
   * By a Practice Admin while the practice isn't suspended, or by the Super Admin who acts in it.
   */
  private static Entry changeOfPractice(String path, Id... more) {
    return changeOfPractice("POST", path, more);
  }

  private static Entry changeOfPractice(String method, String path, Id... more) {
    return ofPracticeAdmin(SignIn.PRACTICE_ADMIN_OR_SUPPORT, method, path, more);
  }

  /** What the Super Admin can't do for the practice, because it is about Requests. */
  private static Entry onlyForItsPracticeAdmin(String method, String path, Id... more) {
    return ofPracticeAdmin(SignIn.PRACTICE_ADMIN, method, path, more);
  }

  private static Entry ofPracticeAdmin(SignIn signIn, String method, String path, Id... more) {
    var ids = new ArrayList<>(List.of(new Id("practice", Practice::id)));
    ids.addAll(List.of(more));
    return new Entry(
        method,
        "/api/staff/practices/{practice}/" + path,
        signIn,
        List.of(),
        Work.OPEN,
        new Names(ids, 404));
  }

  /** By everybody of the practice, while it is active and has record transfers. */
  private static Entry newWorkOfPractice(String path, Id... more) {
    return workOfPractice("POST", path, Work.NEW, more);
  }

  /** By everybody of the practice, while it isn't suspended. */
  private static Entry openWorkOfPractice(String method, String path, Id... more) {
    return workOfPractice(method, path, Work.OPEN, more);
  }

  private static Entry workOfPractice(String method, String path, Work work, Id... more) {
    var ids = new ArrayList<>(List.of(new Id("practice", Practice::id)));
    ids.addAll(List.of(more));
    return new Entry(
        method,
        "/api/staff/practices/{practice}/" + path,
        SignIn.PERSON_OF_PRACTICE,
        List.of(),
        work,
        new Names(ids, 404));
  }

  /** What a visitor does with the form that the own browser opened. */
  private static Entry openForm(String method, String path, SignIn signIn) {
    return new Entry(
        method,
        "/api/visitor/forms/{form}" + path,
        signIn,
        List.of(),
        Work.SHOWN_TO_VISITORS,
        new Names(List.of(new Id("form", Practice::openForm)), 404));
  }

  /** What a visitor does with an Upload Link. */
  private static Entry link(String method, String path, SignIn signIn, int answer, Id... more) {
    var ids = new ArrayList<>(List.of(new Id("link", Practice::link)));
    ids.addAll(List.of(more));
    return new Entry(
        method,
        "/api/visitor/links/{link}" + path,
        signIn,
        List.of(),
        signIn == SignIn.NONE || signIn == SignIn.RELEASED_LINK_VISITOR
            ? Work.NOT_OF_A_PRACTICE
            : Work.SHOWN_TO_VISITORS,
        new Names(ids, answer));
  }

  private static Entry fileOfLink(String path, Id... more) {
    var ids = Stream.concat(Stream.of(new Id("file", Practice::upload)), Stream.of(more));
    return link("POST", "/files/{file}" + path, SignIn.LINK_VISITOR, 401, ids.toArray(Id[]::new));
  }

  static boolean isReachedWhileHelping(Endpoints.Endpoint endpoint) {
    return WHILE_HELPING.contains(endpoint.method() + " " + endpoint.path());
  }

  static Entry of(Endpoints.Endpoint endpoint) {
    return ENTRIES.stream()
        .filter(entry ->
            entry.method().equals(endpoint.method()) && entry.path().equals(endpoint.path()))
        .findFirst()
        .orElseThrow(() ->
            new AssertionError(
                "Add %s %s to EndpointRegistry.ENTRIES, with its sign-in, its kind of work and how it"
                        .formatted(endpoint.method(), endpoint.path())
                    + " is tried from the wrong practice"));
  }
}
