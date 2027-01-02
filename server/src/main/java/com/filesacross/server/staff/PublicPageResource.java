package com.filesacross.server.staff;

import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.PracticeCheck;
import com.filesacross.core.gate.Product;
import com.filesacross.core.identity.Identity;
import com.filesacross.core.pages.PublicPageOverview;
import com.filesacross.core.pages.PublicPageResult;
import com.filesacross.core.pages.PublicPages;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The public page of a practice. Its Practice Admin switches it on and off, and chooses its address
 * once. The Super Admin adds further addresses, and can do nothing else with it, also not while
 * acting in the practice.
 */
@Path("/api/staff/practices/{practice}/public-page")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PublicPageResource {

  /** Where the address of every page begins. */
  private static final String START = "/p/";

  /** What keeps visitors out, whether the page is on or not. */
  public enum StoppedPage {
    SUSPENDED,
    NO_NEW_REQUESTS
  }

  /**
   * @param link the whole one, for a website
   * @param byPractice whether the practice chose it, and not FilesAcross
   */
  @Schema(
      name = "PublicPageAddress",
      requiredProperties = {"address", "link", "addedAt", "byPractice"})
  public record AddressAnswer(String address, String link, Instant addedAt, boolean byPractice) {}

  /**
   * @param phone as digits. Missing until it is filled in
   */
  @Schema(name = "ShownPractice", requiredProperties = "name")
  public record ShownPracticeAnswer(String name, String phone) {
    private static ShownPracticeAnswer of(Identity identity) {
      return identity == null ? null : new ShownPracticeAnswer(identity.name(), identity.phone());
    }
  }

  /**
   * @param available whether there are public pages at all yet
   * @param version to send back with a switch. 0 when it was never on
   * @param addresses all that lead to the page, the newest first. Empty when it was never on
   * @param start what stands before each address, as people read it
   * @param stopped what keeps visitors out at the moment, also of a page that is off or was never
   *     on. Missing when nothing does
   * @param missingChecks those without which it can't be switched on
   * @param now the details as they are
   * @param checked the details that visitors see. Missing when they were never checked
   * @param proposal a free address, for a practice that can choose its first one. Otherwise it is
   *     missing
   */
  @Schema(
      name = "PublicPage",
      requiredProperties = {
        "available",
        "on",
        "version",
        "addresses",
        "start",
        "missingChecks",
        "now"
      })
  public record PublicPageAnswer(
      boolean available,
      boolean on,
      int version,
      List<AddressAnswer> addresses,
      String start,
      StoppedPage stopped,
      List<PracticeCheck> missingChecks,
      ShownPracticeAnswer now,
      ShownPracticeAnswer checked,
      String proposal) {}

  /**
   * @param version as the page showed it
   * @param address only for the first time. Later it stays as it is
   */
  @Schema(requiredProperties = "version")
  public record SwitchOnRequest(Integer version, String address) {}

  /**
   * @param version as above
   */
  @Schema(requiredProperties = "version")
  public record SwitchOffRequest(Integer version) {}

  /**
   * @param address another one for the same page
   */
  @Schema(requiredProperties = "address")
  public record AddAddressRequest(String address) {}

  /**
   * A {@link Problem} with an address that can be taken instead.
   *
   * @param proposal free at this moment. Missing when none was found
   */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record PublicPageProblem(String type, int status, String code, String proposal) {}

  /**
   * A {@link Problem} that ends by itself.
   *
   * @param nextAt when another address can be tried
   */
  @Schema(requiredProperties = {"type", "status", "code", "nextAt"})
  public record AddressLimitProblem(String type, int status, String code, Instant nextAt) {}

  private final PublicPages pages;
  private final CurrentCaller caller;
  private final String visitorOrigin;

  PublicPageResource(
      PublicPages pages,
      CurrentCaller caller,
      @ConfigProperty(name = "filesacross.visitor-origin") String visitorOrigin) {
    this.pages = pages;
    this.caller = caller;
    this.visitorOrigin = visitorOrigin;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_OWN_PUBLIC_PAGE, signIn = SignIn.PRACTICE_ADMIN_OR_SUPPORT)
  @APIResponse(
      responseCode = "200",
      description = "Whether it is on, and its addresses",
      content = @Content(schema = @Schema(implementation = PublicPageAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for a practice of others",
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
  public PublicPageAnswer getPublicPage(@PathParam("practice") UUID practice) {
    checkOwn(practice);
    return answer(pages.find(caller.scope()));
  }

  @POST
  @Path("on")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SWITCH_PUBLIC_PAGE_ON, signIn = SignIn.PRACTICE_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "It is on, also when it was before",
      content = @Content(schema = @Schema(implementation = PublicPageAnswer.class)))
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
      description =
          "not-allowed, practice-suspended, product-off, or practice-not-checked while a check is missing",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for a practice of others",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "public-pages-closed when there are none yet, or public-page-changed because the page showed something else. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "address-misshapen, or address-not-free without saying why",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PublicPageProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "address-limit, after too many addresses that were refused",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = AddressLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response switchPublicPageOn(
      @PathParam("practice") UUID practice, SwitchOnRequest request) {
    checkOwn(practice);
    var asked = ProblemException.unlessPresent(request);
    return answer(
        pages.switchOn(
            caller.scope(),
            caller.signedIn(),
            practice,
            ProblemException.unlessPresent(asked.version()),
            asked.address()));
  }

  @POST
  @Path("off")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SWITCH_PUBLIC_PAGE_OFF, signIn = SignIn.PRACTICE_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "It is off, also when it was before. Its addresses stay with the practice",
      content = @Content(schema = @Schema(implementation = PublicPageAnswer.class)))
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
      description = "not-allowed, or practice-suspended",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, also for a practice of others",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "public-page-changed, because the page showed something else. Nothing was changed",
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
  public Response switchPublicPageOff(
      @PathParam("practice") UUID practice, SwitchOffRequest request) {
    checkOwn(practice);
    var asked = ProblemException.unlessPresent(request);
    return answer(
        pages.switchOff(
            caller.scope(),
            caller.signedIn(),
            practice,
            ProblemException.unlessPresent(asked.version())));
  }

  @GET
  @Path("addresses")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_PUBLIC_PAGE_OF_PRACTICE, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Whether it is on, and its addresses",
      content = @Content(schema = @Schema(implementation = PublicPageAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description = "not-signed-in",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "403",
      description = "not-allowed, also while acting in a practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found",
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
  public PublicPageAnswer seePublicPage(@PathParam("practice") UUID practice) {
    return pages
        .findOf(practice)
        .map(this::answer)
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }

  /** The earlier ones go on. */
  @POST
  @Path("addresses")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ADD_PUBLIC_PAGE_ADDRESS, signIn = SignIn.SUPER_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "It leads to the page, also when it did before",
      content = @Content(schema = @Schema(implementation = PublicPageAnswer.class)))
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
      description = "not-allowed, also while acting in a practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "public-pages-closed, public-page-changed because the practice has chosen no address yet, or address-opens-page because one of its addresses looks the same. Nothing was changed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "address-misshapen, or address-not-free without saying why",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PublicPageProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "address-limit, after too many addresses that were refused",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = AddressLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response addPublicPageAddress(
      @PathParam("practice") UUID practice, AddAddressRequest request) {
    var asked = ProblemException.unlessPresent(request);
    return answer(
        pages
            .addAddress(
                caller.signedIn(), practice, ProblemException.unlessPresent(asked.address()))
            .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND)));
  }

  private void checkOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private Response answer(PublicPageResult result) {
    return switch (result) {
      case PublicPageResult.Done(var page) -> Response.ok(answer(page)).build();
      case PublicPageResult.PagesClosed() ->
          throw new ProblemException(ProblemCode.PUBLIC_PAGES_CLOSED);
      case PublicPageResult.ChangedMeanwhile() ->
          throw new ProblemException(ProblemCode.PUBLIC_PAGE_CHANGED);
      case PublicPageResult.AddressRefused(var isMisshapen, var proposal) -> {
        var problem = isMisshapen ? ProblemCode.ADDRESS_MISSHAPEN : ProblemCode.ADDRESS_NOT_FREE;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new PublicPageProblem("about:blank", problem.status(), problem.code(), proposal))
            .build();
      }
      case PublicPageResult.OpensAlready() ->
          throw new ProblemException(ProblemCode.ADDRESS_OPENS_PAGE);
      case PublicPageResult.Limit(var nextAt) -> {
        var problem = ProblemCode.ADDRESS_LIMIT;
        yield Response.status(problem.status())
            .type(Problem.MEDIA_TYPE)
            .entity(
                new AddressLimitProblem("about:blank", problem.status(), problem.code(), nextAt))
            .build();
      }
    };
  }

  private PublicPageAnswer answer(PublicPageOverview page) {
    return new PublicPageAnswer(
        page.isOpenHere(),
        page.isOn(),
        page.version(),
        page.addresses().stream()
            .map(one ->
                new AddressAnswer(
                    one.address(),
                    visitorOrigin + START + one.address(),
                    one.addedAt(),
                    one.isByPractice()))
            .toList(),
        visitorOrigin.replaceFirst("^https?://", "") + START,
        stopped(page),
        page.practice().missingChecks().stream().sorted().toList(),
        ShownPracticeAnswer.of(page.now()),
        ShownPracticeAnswer.of(page.lastChecked()),
        page.proposal());
  }

  private static StoppedPage stopped(PublicPageOverview page) {
    if (page.practice().suspended()) {
      return StoppedPage.SUSPENDED;
    }
    return page.practice().switchedOn().contains(Product.TRANSFERS)
        ? null
        : StoppedPage.NO_NEW_REQUESTS;
  }
}
