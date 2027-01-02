package com.filesacross.server.staff;

import com.filesacross.core.details.AustralianState;
import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.directory.Directory;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.directory.EntryResult;
import com.filesacross.transfers.directory.NewEntry;
import com.filesacross.transfers.directory.WrongEntry;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The Directory, for the people of a practice. Everything typed travels in the body, never in an
 * address, because addresses end up in logs.
 */
@Path("/api/staff/practices/{practice}/directory")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class DirectoryResource {

  private static final String ABOUT = "about:blank";

  /** Whether somebody called the Old Practice, and it gave its email address. */
  public enum OldPracticeEmail {
    CONFIRMED,
    NOT_CONFIRMED
  }

  /**
   * It says nothing about who added it or confirmed its address, or when.
   *
   * @param listing the public web page that shows the phone number. Only a link for a person
   * @param email missing unless it is confirmed
   * @param sameAs the entry to use instead, when FilesAcross found that both are the same Old
   *     Practice. Missing otherwise
   * @param rejected whether FilesAcross didn't accept it, so that nobody can use it. Missing
   *     otherwise
   */
  @Schema(
      name = "OldPractice",
      requiredProperties = {"id", "name", "suburb", "state", "phone", "listing", "emailState"})
  public record OldPracticeAnswer(
      UUID id,
      String name,
      String suburb,
      AustralianState state,
      String phone,
      String listing,
      OldPracticeEmail emailState,
      String email,
      UUID sameAs,
      Boolean rejected,
      String invented) {

    static OldPracticeAnswer of(DirectoryEntry entry) {
      return new OldPracticeAnswer(
          entry.id(),
          entry.name(),
          entry.suburb(),
          entry.state(),
          entry.phone(),
          entry.listing(),
          entry.email() == null ? OldPracticeEmail.NOT_CONFIRMED : OldPracticeEmail.CONFIRMED,
          entry.email(),
          entry.sameAs(),
          entry.isRejected() ? true : null, null);
    }

    static List<OldPracticeAnswer> all(List<DirectoryEntry> entries) {
      return entries.stream().map(OldPracticeAnswer::of).toList();
    }
  }

  /**
   * The Old Practice of a Request. As above, but it can also be what the Patient wrote on the
   * public page. That has no state, phone number or listing, and nothing can be sent there.
   */
  @Schema(
      name = "AskedOldPractice",
      requiredProperties = {"id", "name", "suburb", "emailState"})
  public record AskedOldPracticeAnswer(
      UUID id,
      String name,
      String suburb,
      AustralianState state,
      String phone,
      String listing,
      OldPracticeEmail emailState,
      String email,
      UUID sameAs,
      Boolean rejected) {

    static AskedOldPracticeAnswer of(DirectoryEntry entry) {
      var all = OldPracticeAnswer.of(entry);
      return new AskedOldPracticeAnswer(
          all.id(),
          all.name(),
          all.suburb(),
          all.state(),
          all.phone(),
          all.listing(),
          all.emailState(),
          all.email(),
          all.sameAs(),
          all.rejected());
    }
  }

  @Schema(requiredProperties = {"text"})
  public record OldPracticeSearch(String text) {}

  /**
   * @param entries the best ones first
   * @param more whether others fit too
   * @param tooShort whether it was too little to search for
   * @param tooLong whether it was too much
   */
  @Schema(
      name = "FoundOldPractices",
      requiredProperties = {"entries", "more", "tooShort", "tooLong"})
  public record FoundAnswer(
      List<OldPracticeAnswer> entries, boolean more, boolean tooShort, boolean tooLong) {}

  /**
   * @param email can be left out
   */
  @Schema(requiredProperties = {"name", "suburb", "phone", "listing"})
  public record OldPracticeDetails(
      String name,
      String suburb,
      AustralianState state,
      String phone,
      String listing,
      String email) {

    NewEntry.Typed typed() {
      return new NewEntry.Typed(name, suburb, state, phone, listing, email);
    }
  }

  /**
   * As it would be saved.
   *
   * @param similar those that look like it, at most 10
   * @param more whether others look like it too
   */
  @Schema(
      name = "CheckedOldPractice",
      requiredProperties = {"name", "suburb", "state", "phone", "listing", "similar", "more"})
  public record CheckedAnswer(
      String name,
      String suburb,
      AustralianState state,
      String phone,
      String listing,
      String email,
      List<OldPracticeAnswer> similar,
      boolean more) {}

  /**
   * @param form made once for each form that is opened, so that sending it again adds nothing twice
   * @param typedBy the email of whoever typed it, as the session said it. An old page can belong to
   *     somebody else
   * @param shown the similar entries that the person has seen, and doesn't mean
   */
  @Schema(requiredProperties = {"form", "typedBy", "details", "shown"})
  public record NewOldPracticeRequest(
      UUID form, String typedBy, OldPracticeDetails details, List<UUID> shown) {}

  /** A {@link Problem} that names everything to correct. */
  @Schema(requiredProperties = {"type", "status", "code", "wrong"})
  public record WrongEntryProblem(String type, int status, String code, List<WrongEntry> wrong) {}

  /**
   * A {@link Problem} with the entry that this form added before, or those that look like it.
   *
   * @param more whether others look like it too
   */
  @Schema(requiredProperties = {"type", "status", "code", "entries", "more"})
  public record EntryExistsProblem(
      String type, int status, String code, List<OldPracticeAnswer> entries, boolean more) {}

  /** A {@link Problem} that says when the practice can add another one. */
  @Schema(requiredProperties = {"type", "status", "code", "nextAt"})
  public record EntryLimitProblem(String type, int status, String code, Instant nextAt) {}

  private final Directory directory;
  private final CurrentCaller caller;

  DirectoryResource(Directory directory, CurrentCaller caller) {
    this.directory = directory;
    this.caller = caller;
  }

  @POST
  @Path("search")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.FIND_SHARED_ENTRY, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "Those that fit, at most 10",
      content = @Content(schema = @Schema(implementation = FoundAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, product-off or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public FoundAnswer searchOldPractices(
      @PathParam("practice") UUID practice, OldPracticeSearch request) {
    onlyOwn(practice);
    var text = ProblemException.unlessPresent(ProblemException.unlessPresent(request).text());
    var found = directory.search(caller.scope(), text);
    return new FoundAnswer(
        OldPracticeAnswer.all(found.entries()), found.more(), found.tooShort(), found.tooLong());
  }

  /** So that the page can show what will be saved, and what looks like it, before it is saved. */
  @POST
  @Path("entries/check")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ADD_SHARED_ENTRY, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It can be saved like this. Nothing was saved yet",
      content = @Content(schema = @Schema(implementation = CheckedAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, product-off or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "entry-wrong, with everything that must be corrected. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongEntryProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response checkOldPractice(
      @PathParam("practice") UUID practice, OldPracticeDetails request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request).typed();
    return answer(directory.check(caller.scope(), typed));
  }

  @POST
  @Path("entries")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ADD_SHARED_ENTRY, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It is in the Directory. Also when the same form was sent before",
      content = @Content(schema = @Schema(implementation = OldPracticeAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, product-off or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for another practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "entry-similar, when an entry looks like it that this request does not name as shown, or form-used, with the entry that this form added before with other details. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = EntryExistsProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "entry-wrong, with everything that must be corrected. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = WrongEntryProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "entry-limit, and nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = EntryLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response addOldPractice(
      @PathParam("practice") UUID practice, NewOldPracticeRequest request) {
    onlyOwn(practice);
    var typed = ProblemException.unlessPresent(request);
    if (!caller.session().email().equals(ProblemException.unlessPresent(typed.typedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    var shown = ProblemException.unlessPresent(typed.shown());
    shown.forEach(ProblemException::unlessPresent);
    return answer(
        directory.add(
            caller.scope(),
            caller.signedIn(),
            ProblemException.unlessPresent(typed.form()),
            ProblemException.unlessPresent(typed.details()).typed(),
            Set.copyOf(shown)));
  }

  private static Response answer(EntryResult result) {
    return switch (result) {
      case EntryResult.Added(var entry) -> Response.ok(OldPracticeAnswer.of(entry)).build();
      case EntryResult.CanBeAdded(var entry, var similar, var more) ->
          Response.ok(
                  new CheckedAnswer(
                      entry.name(),
                      entry.suburb(),
                      entry.state(),
                      entry.phone(),
                      entry.listing(),
                      entry.email(),
                      OldPracticeAnswer.all(similar),
                      more))
              .build();
      case EntryResult.Wrong(var fields) -> {
        var problem = ProblemCode.ENTRY_WRONG;
        yield problem(
            problem, new WrongEntryProblem(ABOUT, problem.status(), problem.code(), fields));
      }
      case EntryResult.Similar(var entries, var more) ->
          exists(ProblemCode.ENTRY_SIMILAR, entries, more);
      case EntryResult.FormUsed(var entry) -> exists(ProblemCode.FORM_USED, List.of(entry), false);
      case EntryResult.Limit(var nextAt) -> {
        var problem = ProblemCode.ENTRY_LIMIT;
        yield problem(
            problem, new EntryLimitProblem(ABOUT, problem.status(), problem.code(), nextAt));
      }
    };
  }

  private static Response exists(ProblemCode problem, List<DirectoryEntry> entries, boolean more) {
    return problem(
        problem,
        new EntryExistsProblem(
            ABOUT, problem.status(), problem.code(), OldPracticeAnswer.all(entries), more));
  }

  private static Response problem(ProblemCode problem, Object body) {
    return Response.status(problem.status()).type(Problem.MEDIA_TYPE).entity(body).build();
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
