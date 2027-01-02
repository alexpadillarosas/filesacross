package com.filesacross.server.visitor;

import com.filesacross.core.access.Grants.TimeLeft;
import com.filesacross.core.gate.Action;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentPageVisitor;
import com.filesacross.server.access.PageCookies;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.Context;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Clock;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The public page of a practice, which anybody can open. The address travels in the body, so that
 * it stands in no log of the server, and every later call names the page by its ID, which is no
 * secret. Nothing here says anything about a person.
 */
@Path("/api/visitor/public-pages")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class PublicPageVisitResource {

  /**
   * @param address what stands after "/p/". Capitals count as small letters
   */
  @Schema(requiredProperties = "address")
  public record OpenPageRequest(String address) {}

  /**
   * @param page names it in every other call
   * @param visit of this browser. With another one, whatever was typed before is over
   * @param name of the practice, as it was checked last
   * @param phone the same, as people write it
   * @param colour that the practice chose. Nobody checked whether it can be read. Left out without
   *     one
   * @param mostOldPractices that one form can name
   * @param codesPerHour how many codes one email address can get, to confirm it
   * @param secondsLeft until the page begins again in this browser
   * @param secondsUntilWarning until the page must say so
   * @param canStay whether it gets longer when the visitor does something. Otherwise this is the
   *     longest time of a visit
   */
  @Schema(
      name = "OpenPage",
      requiredProperties = {
        "page",
        "visit",
        "name",
        "phone",
        "mostOldPractices",
        "codesPerHour",
        "secondsLeft",
        "secondsUntilWarning",
        "canStay"
      })
  public record OpenPageAnswer(
      UUID page,
      UUID visit,
      String name,
      String phone,
      String colour,
      int mostOldPractices,
      int codesPerHour,
      long secondsLeft,
      long secondsUntilWarning,
      boolean canStay) {

    private static OpenPageAnswer of(PublicPages.Shown shown) {
      TimeLeft time = shown.time();
      return new OpenPageAnswer(
          shown.page(),
          shown.visit(),
          shown.name(),
          shown.phone(),
          shown.colour(),
          shown.mostRecipients(),
          shown.codesPerHour(),
          time.untilEnd().toSeconds(),
          time.untilWarning().toSeconds(),
          time.canStay());
    }
  }

  private final PublicPages pages;
  private final CurrentPageVisitor visitor;
  private final Clock clock;

  PublicPageVisitResource(PublicPages pages, CurrentPageVisitor visitor, Clock clock) {
    this.pages = pages;
    this.visitor = visitor;
    this.clock = clock;
  }

  /**
   * Also opens a page again, with another secret. Once its time was over, nothing that was there
   * before is found.
   */
  @POST
  @Path("open")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.OPEN_PUBLIC_PAGE, signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description = "The page is open in this browser",
      content = @Content(schema = @Schema(implementation = OpenPageAnswer.class)))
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
          "page-not-available, the same for every reason and for an address that nobody has",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response openPublicPage(@Context HttpHeaders headers, OpenPageRequest request) {
    var address = ProblemException.unlessPresent(ProblemException.unlessPresent(request).address());
    var browser = new PageCookies(headers.getCookies());
    var opened =
        pages
            .open(address, browser)
            .orElseThrow(() -> new ProblemException(ProblemCode.PAGE_NOT_AVAILABLE));
    var answer = Response.ok(OpenPageAnswer.of(opened.shown()));
    browser
        .keeping(opened, clock.instant())
        .forEach(cookie -> answer.header(HttpHeaders.SET_COOKIE, cookie));
    return answer.build();
  }

  /**
   * The visitor did something, or came back to the page, so its time begins again, but never for
   * longer than a visit can last.
   */
  @POST
  @Path("{page}/continue")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.USE_PUBLIC_PAGE, signIn = SignIn.PAGE_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "The page is still open, with what it shows now",
      content = @Content(schema = @Schema(implementation = OpenPageAnswer.class)))
  @APIResponse(
      responseCode = "404",
      description = "page-not-available, as above, and when it isn't open in this browser",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public OpenPageAnswer continueOnPublicPage(@PathParam("page") UUID page) {
    return pages
        .goOn(visitor.visit(), visitor.token())
        .map(OpenPageAnswer::of)
        .orElseThrow(() -> new ProblemException(ProblemCode.PAGE_NOT_AVAILABLE));
  }
}
