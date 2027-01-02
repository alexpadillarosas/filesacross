package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.settings.SettingChanges;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.SettingAnswers.AllAnswer;
import com.filesacross.server.staff.SettingAnswers.OpenWorkCount;
import com.filesacross.server.staff.SettingAnswers.OpenWorkRequest;
import com.filesacross.server.staff.SettingAnswers.SavedSetting;
import com.filesacross.server.staff.SettingAnswers.SettingHistory;
import com.filesacross.server.staff.SettingAnswers.SettingHistoryRequest;
import com.filesacross.server.staff.SettingAnswers.SettingRequest;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * What counts for the platform, by the Super Admin (FR-30). Nothing here switches a protection off.
 */
@Path("/api/staff/settings")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class SettingsResource {

  private final SettingChanges changes;
  private final CurrentCaller caller;

  SettingsResource(SettingChanges changes, CurrentCaller caller) {
    this.changes = changes;
    this.caller = caller;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SETTINGS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Every setting that there is",
      content = @Content(schema = @Schema(implementation = AllAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed",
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
  public AllAnswer listSettings() {
    return AllAnswer.of(changes.all(), false);
  }

  @POST
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHANGE_SETTING, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Saved, also when the same was saved before",
      content = @Content(schema = @Schema(implementation = SavedSetting.class)))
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
      description = "not-allowed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, when somebody else is signed in than pressed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "setting-changed, when it has another value than the page showed. Nothing was saved, as with everything below",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description =
          "setting-out-of-range, or setting-contradicts with the setting that it doesn't fit",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema =
                  @Schema(
                      oneOf = {
                        SettingAnswers.SettingRangeProblem.class,
                        SettingAnswers.SettingContradictsProblem.class
                      })))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response saveSetting(SettingRequest request) {
    var typed = ProblemException.unlessPresent(request);
    var wanted = typed.wanted();
    if (!caller.session().email().equals(ProblemException.unlessPresent(typed.pressedBy()))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    return SettingAnswers.answer(changes.save(caller.signedIn(), wanted), false);
  }

  /** A body, because the setting is no ID. */
  @POST
  @Path("history")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SETTINGS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "The newest 50 changes: who changed it, when, and the old and the new values",
      content = @Content(schema = @Schema(implementation = SettingHistory.class)))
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
      description = "not-allowed",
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
  public SettingHistory listSettingChanges(SettingHistoryRequest request) {
    var setting = ProblemException.unlessPresent(ProblemException.unlessPresent(request).setting());
    return changes
        .earlier(caller.scope(), setting)
        .map(SettingHistory::of)
        .orElseThrow(() -> new ProblemException(ProblemCode.BAD_REQUEST));
  }

  /** Asked when somebody opens the form of this setting. A body, as for the history. */
  @POST
  @Path("open-work")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_SETTINGS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "How many open Requests a new value would count for now",
      content = @Content(schema = @Schema(implementation = OpenWorkCount.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request, also for a setting that never does this",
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
      description = "not-allowed",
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
  public OpenWorkCount countOpenWork(OpenWorkRequest request) {
    var setting = ProblemException.unlessPresent(ProblemException.unlessPresent(request).setting());
    return changes
        .countOpen(caller.scope(), setting)
        .map(found -> new OpenWorkCount(found.count()))
        .orElseThrow(() -> new ProblemException(ProblemCode.BAD_REQUEST));
  }
}
