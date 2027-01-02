package com.filesacross.server.staff;

import com.filesacross.core.access.Grants.EndReason;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.RefusedException;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.FormEmailProblem;
import com.filesacross.transfers.requests.NotSent;
import com.filesacross.transfers.requests.RequestEvent;
import com.filesacross.transfers.requests.ReturnedWhy;
import com.filesacross.transfers.requests.Status;
import com.filesacross.transfers.requests.SupportEmail;
import com.filesacross.transfers.requests.SupportProblem;
import com.filesacross.transfers.requests.SupportProblems;
import com.filesacross.transfers.requests.SupportRequest;
import com.filesacross.transfers.requests.SupportView;
import com.filesacross.transfers.requests.SupportViews;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The Super Admin finds out why a Request is stuck (FR-31). It only reads, and writes down each
 * Request that is opened. Nothing of {@link RequestResource} is used here, because the people of a
 * practice see more. Everybody else hears that there is no such address.
 */
@Path("/api/staff/support")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class SupportResource {

  /**
   * Either a Reference, or a practice.
   *
   * @param reference as somebody typed it
   * @param before with a practice: the last Request of the list so far, to go on after it
   * @param beforeMadeAt when that one was made, as the list said it
   */
  @Schema(name = "SupportSearch")
  public record SearchRequest(String reference, UUID practice, UUID before, Instant beforeMadeAt) {}

  /**
   * A Request without anything about its Patient.
   *
   * @param oldPractice left out while only a visitor has typed one
   * @param status left out when only a later release knows it
   * @param sentAt for the first time
   */
  @Schema(
      name = "SupportRequest",
      requiredProperties = {"id", "reference", "newPractice", "since", "madeAt"})
  public record RequestAnswer(
      UUID id,
      String reference,
      String newPractice,
      String oldPractice,
      Status status,
      Instant since,
      Instant madeAt,
      Instant sentAt) {

    static RequestAnswer of(SupportRequest request) {
      return new RequestAnswer(
          request.id(),
          request.reference(),
          request.newPractice(),
          request.oldPractice(),
          request.status(),
          request.since(),
          request.madeAt(),
          request.sentAt());
    }
  }

  /**
   * @param requests the newest first, at most 50
   * @param more whether there are older ones
   */
  @Schema(
      name = "SupportFound",
      requiredProperties = {"requests", "more"})
  public record FoundAnswer(List<RequestAnswer> requests, boolean more) {}

  /**
   * As {@link SupportView.Email}. Never to whom it went, or what it said. What only a later release
   * knows is left out.
   */
  @Schema(
      name = "SupportEmailSent",
      requiredProperties = {"madeAt"})
  public record EmailAnswer(SupportEmail email, Instant madeAt, EmailState state) {

    static EmailAnswer of(SupportView.Email email) {
      return new EmailAnswer(email.email(), email.madeAt(), email.state());
    }
  }

  /** As {@link SupportView.File}. Never its name or its ID. */
  @Schema(
      name = "SupportFile",
      requiredProperties = {"size"})
  public record FileAnswer(
      Integer round,
      Integer number,
      SupportView.SupportFileState state,
      Instant since,
      long size,
      SupportView.SupportRefusal why) {

    static FileAnswer of(SupportView.File file) {
      return new FileAnswer(
          file.round(), file.number(), file.state(), file.since(), file.size(), file.why());
    }
  }

  /** As {@link SupportView.Entry}. What isn't about its kind is left out. */
  @Schema(
      name = "SupportEntry",
      requiredProperties = {"id", "event", "at"})
  public record EntryAnswer(
      UUID id,
      RequestEvent event,
      Instant at,
      SupportView.SupportBy by,
      Status from,
      Status to,
      ClosedReason closedReason,
      EndReason ended,
      NotSent notSent,
      SupportView.SupportRefusal refused,
      ReturnedWhy returned,
      FormEmailProblem emailProblem,
      LocalDate dayBefore,
      LocalDate dayAfter,
      Integer files,
      Integer leftOut,
      Integer blocked,
      Integer reminder,
      Integer file,
      Integer round,
      Integer days,
      Integer wrongTries) {

    static EntryAnswer of(SupportView.Entry entry) {
      return new EntryAnswer(
          entry.id(),
          entry.event(),
          entry.at(),
          entry.by(),
          entry.from(),
          entry.to(),
          entry.closedReason(),
          entry.ended(),
          entry.notSent(),
          entry.refused(),
          entry.returned(),
          entry.emailProblem(),
          entry.dayBefore(),
          entry.dayAfter(),
          entry.files(),
          entry.leftOut(),
          entry.blocked(),
          entry.reminder(),
          entry.file(),
          entry.round(),
          entry.days(),
          entry.wrongTries());
    }
  }

  /**
   * One Request, with its Patient's name and date of birth and nothing else about a person.
   *
   * @param asOf all of it is from this moment
   * @param closedReason why it ended
   * @param notSent why it wasn't sent after somebody had pressed "Send"
   * @param signBy until when it can be signed
   * @param sendBy until when it can be sent
   * @param deleteAt when it is deleted
   * @param suspended whether its practice is suspended now
   * @param emails the newest first, at most 200
   * @param moreEmails whether there are older ones
   * @param files the newest first, at most 200
   * @param moreFiles whether there are older ones
   * @param history the newest first, at most 500
   * @param moreHistory whether there are older entries
   * @param notShown how many entries only a later release knows
   */
  @Schema(
      name = "SupportOpened",
      requiredProperties = {
        "asOf",
        "request",
        "patientName",
        "dateOfBirth",
        "suspended",
        "emails",
        "moreEmails",
        "files",
        "moreFiles",
        "history",
        "moreHistory",
        "notShown"
      })
  public record OpenedAnswer(
      Instant asOf,
      RequestAnswer request,
      String patientName,
      LocalDate dateOfBirth,
      ClosedReason closedReason,
      NotSent notSent,
      Instant signBy,
      Instant sendBy,
      Instant deleteAt,
      boolean suspended,
      List<EmailAnswer> emails,
      boolean moreEmails,
      List<FileAnswer> files,
      boolean moreFiles,
      List<EntryAnswer> history,
      boolean moreHistory,
      int notShown) {

    static OpenedAnswer of(SupportView view) {
      return new OpenedAnswer(
          view.asOf(),
          RequestAnswer.of(view.request()),
          view.patientName(),
          view.dateOfBirth(),
          view.closedReason(),
          view.notSent(),
          view.signBy(),
          view.sendBy(),
          view.deleteAt(),
          view.isSuspended(),
          view.emails().stream().map(EmailAnswer::of).toList(),
          view.areEmailsLeft(),
          view.files().stream().map(FileAnswer::of).toList(),
          view.areFilesLeft(),
          view.history().stream().map(EntryAnswer::of).toList(),
          view.isMoreLeft(),
          view.notShown());
    }

    /** Never the name or the date of birth, because this can get into a log. */
    @Override
    public String toString() {
      return "OpenedAnswer " + request.id();
    }
  }

  /**
   * @param oldPractice left out while only a visitor has typed one
   * @param problem left out when only a later release knows it
   * @param since when it began. For an email, when it was written
   */
  @Schema(
      name = "SupportStuck",
      requiredProperties = {"request", "reference", "newPractice", "since"})
  public record StuckAnswer(
      UUID request,
      String reference,
      String newPractice,
      String oldPractice,
      SupportProblem problem,
      Instant since) {

    static StuckAnswer of(SupportProblems.Stuck stuck) {
      return new StuckAnswer(
          stuck.request(),
          stuck.reference(),
          stuck.newPractice(),
          stuck.oldPractice(),
          stuck.problem(),
          stuck.since());
    }
  }

  /**
   * @param problems the oldest first, at most 200. A Request is there once for each problem
   * @param more whether there are more
   */
  @Schema(
      name = "SupportProblems",
      requiredProperties = {"problems", "more"})
  public record ProblemsAnswer(List<StuckAnswer> problems, boolean more) {}

  /**
   * @param by the name of whoever opened it. Left out without one
   * @param byRemoved whether that account isn't there any more
   * @param practice its name as it is now
   * @param reference left out when the Request was deleted since
   */
  @Schema(
      name = "SupportOpening",
      requiredProperties = {"id", "at", "byRemoved"})
  public record OpeningAnswer(
      UUID id, Instant at, String by, boolean byRemoved, String practice, String reference) {

    static OpeningAnswer of(SupportViews.Opening opening) {
      return new OpeningAnswer(
          opening.id(),
          opening.at(),
          opening.by(),
          opening.isByRemoved(),
          opening.practice(),
          opening.reference());
    }
  }

  /**
   * @param openings the newest first, at most 100
   * @param more whether there are older ones
   */
  @Schema(
      name = "SupportLog",
      requiredProperties = {"openings", "more"})
  public record LogAnswer(List<OpeningAnswer> openings, boolean more) {}

  private final SupportViews views;
  private final SupportProblems problems;
  private final CurrentCaller caller;

  SupportResource(SupportViews views, SupportProblems problems, CurrentCaller caller) {
    this.views = views;
    this.problems = problems;
    this.caller = caller;
  }

  /** A POST, so that no Reference gets into an address or a log of addresses. */
  @POST
  @Path("search")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEARCH_FOR_SUPPORT, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Requests of any practice, without anything about a Patient",
      content = @Content(schema = @Schema(implementation = FoundAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, as for an address that doesn't exist. Everybody but the Super Admin hears this, also without a session",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public FoundAnswer searchForSupport(SearchRequest body) {
    if (body == null
        || (body.reference() == null) == (body.practice() == null)
        || (body.before() == null) != (body.beforeMadeAt() == null)
        || body.reference() != null && body.before() != null) {
      throw new ProblemException(ProblemCode.BAD_REQUEST);
    }
    var found =
        body.reference() != null
            ? views.byReference(body.reference())
            : views.ofPractice(
                body.practice(),
                body.before() == null
                    ? null
                    : new SupportViews.Place(body.beforeMadeAt(), body.before()));
    return new FoundAnswer(
        found.requests().stream().map(RequestAnswer::of).toList(), found.isMoreLeft());
  }

  /** A POST, because it writes the log. Each answer has an entry of its own there. */
  @POST
  @Path("requests/{request}/openings")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.OPEN_FOR_SUPPORT, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "The Request, and it is written down who opened it",
      content = @Content(schema = @Schema(implementation = OpenedAnswer.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, when there is no such Request, and as for an address that doesn't exist for everybody but the Super Admin, also without a session. Then nothing is written down",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing is written down",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public OpenedAnswer openForSupport(@PathParam("request") UUID request) {
    try {
      return views
          .open(caller.signedIn(), request)
          .map(OpenedAnswer::of)
          .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
    } catch (RefusedException _) {
      // Whoever isn't the Super Admin any more hears the same as everybody else.
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  @GET
  @Path("problems")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SUPPORT_PROBLEMS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Requests of every practice in which something is stuck",
      content = @Content(schema = @Schema(implementation = ProblemsAnswer.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, as for an address that doesn't exist. Everybody but the Super Admin hears this, also without a session",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public ProblemsAnswer listSupportProblems() {
    var found = problems.find();
    return new ProblemsAnswer(
        found.stuck().stream().map(StuckAnswer::of).toList(), found.isMoreLeft());
  }

  /**
   * @param before the opening after which to go on. Without it, the newest
   */
  @GET
  @Path("openings")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SUPPORT_LOG, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Who opened which Request here, and when",
      content = @Content(schema = @Schema(implementation = LogAnswer.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, as for an address that doesn't exist. Everybody but the Super Admin hears this, also without a session",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public LogAnswer listSupportOpenings(@QueryParam("before") UUID before) {
    var log = views.log(before);
    return new LogAnswer(log.openings().stream().map(OpeningAnswer::of).toList(), log.isMoreLeft());
  }
}
