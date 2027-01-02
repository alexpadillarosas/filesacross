package com.filesacross.server.visitor;

import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.LinkCookies;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.transfers.requests.ReleaseNews;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * What an Old Practice still hears after the practice got its files. Its link has ended then, so
 * every other call is refused.
 */
@Path("/api/visitor/links")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class ReleaseResource {

  private final ReleaseNews news;

  ReleaseResource(ReleaseNews news) {
    this.news = news;
  }

  /**
   * @param released whether the practice has the files
   * @param at when it got them. Left out when it hasn't
   * @param files their IDs, as the page knows them. Never a name. Empty when it hasn't
   * @param leftOut why each file is missing that was left out, also in another window. Empty when
   *     the record is complete, and when the practice hasn't got it
   * @param ending what came of a link that was for missing files. Left out for every other one
   * @param address where the Request was sent to, so that the page can say which one it means. Left
   *     out when it hasn't
   */
  @Schema(
      name = "Released",
      requiredProperties = {"released", "files", "leftOut"})
  public record ReleasedAnswer(
      boolean released,
      Instant at,
      List<UUID> files,
      List<RefusedWhy> leftOut,
      AddingEnding ending,
      String address) {

    /** Only the first one means that nothing is missing any more, as far as anybody can know. */
    @Schema(name = "AddingEnding")
    public enum AddingEnding {
      COMPLETE,
      ADDED,
      INCOMPLETE
    }

    private static final ReleasedAnswer NO =
        new ReleasedAnswer(false, null, List.of(), List.of(), null, null);
  }

  /**
   * For the page that sent the files, as soon as its link doesn't work any more. Asking isn't
   * activity, so the visit ends when it would have ended.
   */
  @POST
  @Path("{link}/released")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_RELEASE, signIn = SignIn.RELEASED_LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description =
          "Whether the practice has what was sent with this link. False for everybody whose browser didn't have it open after the code, also for a link that doesn't exist",
      content = @Content(schema = @Schema(implementation = ReleasedAnswer.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, for what is no ID",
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
  public ReleasedAnswer wereFilesReleased(
      @PathParam("link") UUID link, @Context HttpHeaders headers) {
    return news.find(link, new LinkCookies(headers.getCookies()).visit(link))
        .map(found ->
            new ReleasedAnswer(
                true,
                found.at(),
                found.files(),
                found.leftOut(),
                found.ending() == null
                    ? null
                    : ReleasedAnswer.AddingEnding.valueOf(found.ending().name()),
                found.sentTo()))
        .orElse(ReleasedAnswer.NO);
  }
}
