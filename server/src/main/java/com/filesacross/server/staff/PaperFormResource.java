package com.filesacross.server.staff;

import com.filesacross.core.files.FileKind;
import com.filesacross.core.files.IncomingFiles.NewUpload;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.files.Upload;
import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.files.ScanFile;
import com.filesacross.server.staff.SignedFormResource.SignerAnswer;
import com.filesacross.server.staff.SignerCheckResource.SignerCheckAnswer;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.visitor.FormResource;
import com.filesacross.server.visitor.FormResource.TypedSignerRequest;
import com.filesacross.server.visitor.UploadResource;
import com.filesacross.server.visitor.UploadResource.LimitsAnswer;
import com.filesacross.server.visitor.UploadResource.PartRequest;
import com.filesacross.server.visitor.UploadResource.UploadProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.FormText.Detail;
import com.filesacross.transfers.requests.PaperConfirmResult;
import com.filesacross.transfers.requests.PaperConfirmResult.WhyVersion;
import com.filesacross.transfers.requests.PaperForms;
import com.filesacross.transfers.requests.PaperLookResult;
import com.filesacross.transfers.requests.PaperPrintResult;
import com.filesacross.transfers.requests.PaperScan;
import com.filesacross.transfers.requests.PaperText;
import com.filesacross.transfers.requests.PaperUploads;
import com.filesacross.transfers.requests.PaperUploads.Attaching;
import com.filesacross.transfers.requests.SignerChecks;
import com.filesacross.transfers.requests.SigningPack;
import com.filesacross.transfers.requests.UploadResult;
import com.filesacross.transfers.requests.WhoSigns;
import com.filesacross.transfers.requests.WrongPaper;
import com.filesacross.transfers.requests.WrongSigner;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The form of one Request that somebody signs on paper: printing it, attaching its scan, and saying
 * that it is the right one. The scan goes straight to the store, as the files of an Old Practice,
 * and comes back through this server, which keeps nothing of it.
 */
@Path("/api/staff/practices/{practice}/requests/{request}/paper-form")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class PaperFormResource {

  /**
   * @param pressedBy the email of whoever pressed, as the session said it. An old page can belong
   *     to somebody else
   */
  @Schema(requiredProperties = "pressedBy")
  public record PressedRequest(String pressedBy) {}

  @Schema(
      name = "PaperDetail",
      requiredProperties = {"label", "value"})
  public record DetailAnswer(String label, String value) {

    private static DetailAnswer of(Detail detail) {
      return new DetailAnswer(detail.label(), detail.value());
    }
  }

  /**
   * What somebody fills in by hand.
   *
   * @param lines to write on, each with its label
   * @param signsAs the label of the choices. Left out when the Patient signs
   * @param choices each to tick. Behind the last one is a line to write on
   */
  @Schema(
      name = "PaperSigning",
      requiredProperties = {"heading", "lines", "choices", "agreement", "signature", "date"})
  public record SigningAnswer(
      String heading,
      List<String> lines,
      String signsAs,
      List<String> choices,
      String agreement,
      String signature,
      String date) {

    private static SigningAnswer of(PaperText.Signing signing) {
      var signsAs = signing.signsAs();
      return new SigningAnswer(
          signing.heading(),
          signing.lines(),
          signsAs == null ? null : signsAs.label(),
          signsAs == null ? List.of() : signsAs.choices(),
          signing.agreement(),
          signing.signature(),
          signing.date());
    }
  }

  /**
   * One form to print. The first three stand at the foot of each page, and the last three aren't on
   * the paper.
   *
   * @param oldPractice the only one that is on it
   * @param place which one of those that still wait for a signature this is, from 1 on
   * @param of how many there are
   * @param next the Request that comes after it. Left out for the last one
   */
  @Schema(
      name = "PaperToSign",
      requiredProperties = {
        "reference",
        "version",
        "title",
        "practice",
        "practiceDetail",
        "intro",
        "detailsHeading",
        "details",
        "agreeHeading",
        "agree",
        "knowHeading",
        "know",
        "signing",
        "oldPractice",
        "place",
        "of"
      })
  public record PaperAnswer(
      String reference,
      int version,
      String title,
      String practice,
      DetailAnswer practiceDetail,
      String intro,
      String detailsHeading,
      List<DetailAnswer> details,
      String agreeHeading,
      String agree,
      String knowHeading,
      List<String> know,
      SigningAnswer signing,
      String oldPractice,
      int place,
      int of,
      UUID next) {

    private static PaperAnswer of(PaperPrintResult.Printed printed) {
      var text = printed.text();
      return new PaperAnswer(
          printed.reference(),
          printed.version(),
          text.title(),
          text.practice(),
          DetailAnswer.of(text.practiceDetails()),
          text.intro(),
          text.detailsHeading(),
          text.details().stream().map(DetailAnswer::of).toList(),
          text.agreeHeading(),
          text.oldPractice(),
          text.knowHeading(),
          text.know(),
          SigningAnswer.of(text.signing()),
          printed.oldPractice().name(),
          printed.place(),
          printed.of(),
          printed.next());
    }
  }

  /** Where a scan is. */
  public enum ScanState {
    UPLOADING,
    /** It has arrived whole. Whether anything is wrong with it, nobody knows yet. */
    CHECKING,
    /** Somebody can look at it, and then confirm it. */
    READY;

    private static ScanState of(Upload.Shown file) {
      return switch (file.state()) {
        case UPLOADING -> UPLOADING;
        case CLEARED -> READY;
        case SCANNING, CHECKING, NEEDS_CONFIRMATION, PASSED, LOCKED, REMOVING -> CHECKING;
      };
    }
  }

  /**
   * The name that it had isn't known here.
   *
   * @param size in bytes
   * @param modified in milliseconds since 1970
   * @param partSize in bytes, of each part but the last
   * @param begun the parts whose checksums must fit when somebody chooses the file again
   * @param late whether its check takes longer than usual
   */
  @Schema(
      name = "PaperScanFile",
      requiredProperties = {"id", "kind", "size", "modified", "partSize", "state", "begun", "late"})
  public record ScanFileAnswer(
      UUID id,
      FileKind kind,
      long size,
      long modified,
      int partSize,
      ScanState state,
      List<Integer> begun,
      boolean late) {

    private static ScanFileAnswer of(Upload.Shown file, boolean isLate) {
      return file == null
          ? null
          : new ScanFileAnswer(
              file.id(),
              file.kind(),
              file.size(),
              file.modified(),
              file.partSize(),
              ScanState.of(file),
              file.begun(),
              isLate);
    }
  }

  /**
   * @param canPrint whether a form can be signed on paper here at all
   * @param canAttach whether a scan can be attached and confirmed now
   * @param file left out when there is none
   * @param refused why the last one wasn't accepted. Left out otherwise
   * @param keptUntil when it is deleted unless somebody confirms it. Left out without one
   * @param lookedAt whether whoever asks has looked at it
   */
  @Schema(
      name = "PaperScan",
      requiredProperties = {"canPrint", "canAttach", "lookedAt", "limits"})
  public record ScanAnswer(
      boolean canPrint,
      boolean canAttach,
      ScanFileAnswer file,
      RefusedWhy refused,
      Instant keptUntil,
      boolean lookedAt,
      LimitsAnswer limits) {

    private static ScanAnswer of(PaperScan scan, boolean isOn) {
      return new ScanAnswer(
          isOn,
          isOn && scan.canAttach(),
          ScanFileAnswer.of(scan.file(), scan.isLate()),
          scan.refused(),
          scan.keptUntil(),
          scan.wasLookedAt(),
          LimitsAnswer.of(scan.limits()));
    }
  }

  /**
   * @param press an ID made by the page before its first try, and sent again with each repeat
   * @param size in bytes
   * @param modified when the file was last changed, in milliseconds since 1970
   */
  @Schema(requiredProperties = {"pressedBy", "press", "name", "size", "modified"})
  public record AttachRequest(String pressedBy, UUID press, String name, Long size, Long modified) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "AttachRequest " + press;
    }
  }

  /**
   * @param parts those that were begun, of the file that was chosen again
   */
  @Schema(requiredProperties = {"pressedBy", "parts"})
  public record ContinueScanRequest(String pressedBy, List<PartRequest> parts) {}

  /**
   * @param number from 1 on
   * @param checksum as for the files of an Old Practice
   */
  @Schema(requiredProperties = {"pressedBy", "number", "checksum"})
  public record ScanPartRequest(String pressedBy, Integer number, String checksum) {}

  /**
   * What stands on the paper, as somebody typed it, and what they say about the scan.
   *
   * @param file the scan that the page showed
   * @param version left out when nothing was typed
   * @param signedOn the day beside the signature: day, month and year, or 2026-11-30
   * @param helper who helped the Patient. Left out when nobody did
   * @param signer who signed for the Patient. Left out when the Patient did
   */
  @Schema(requiredProperties = {"pressedBy", "file", "signedOn", "readable", "signed", "rightForm"})
  public record ConfirmPaperRequest(
      String pressedBy,
      UUID file,
      Integer version,
      String signedOn,
      String helper,
      TypedSignerRequest signer,
      Boolean readable,
      Boolean signed,
      Boolean rightForm) {

    private PaperForms.Typed typed() {
      return new PaperForms.Typed(
          ProblemException.unlessPresent(file),
          version,
          ProblemException.unlessPresent(signedOn),
          helper == null && signer == null
              ? WhoSigns.Typed.NOTHING
              : FormResource.who(helper, signer),
          ProblemException.unlessPresent(readable),
          ProblemException.unlessPresent(signed),
          ProblemException.unlessPresent(rightForm));
    }

    /** As above. */
    @Override
    public String toString() {
      return "ConfirmPaperRequest " + file;
    }
  }

  /**
   * A {@link Problem} with everything that must be corrected.
   *
   * @param wrong only for "paper-wrong"
   * @param who the same about whoever signed or helped
   * @param why what is wrong with the version. Only for "paper-version"
   * @param newest the version that can be confirmed. Only when an older one was typed
   */
  @Schema(requiredProperties = {"type", "status", "code"})
  public record PaperProblem(
      String type,
      int status,
      String code,
      Set<WrongPaper> wrong,
      Set<WrongSigner> who,
      WhyVersion why,
      Integer newest) {}

  /**
   * The form of one Request that somebody signed on paper. Everything but the last four was typed
   * by somebody of the practice, and doesn't prove who signed.
   *
   * @param signedOn the day beside the signature
   * @param version that stands on the paper
   * @param helper the name of whoever helped the Patient. Left out when nobody did
   * @param signer left out when the Patient signed
   * @param at when somebody confirmed it
   * @param by who that was. Left out when that person has no name
   * @param check of whoever signed for the Patient. Left out until somebody recorded it
   * @param canCheck whether it can be recorded or corrected now
   */
  @Schema(
      name = "PaperForm",
      requiredProperties = {"kind", "signedOn", "version", "at", "canCheck"})
  public record PaperFormAnswer(
      FileKind kind,
      LocalDate signedOn,
      int version,
      String helper,
      SignerAnswer signer,
      Instant at,
      String by,
      SignerCheckAnswer check,
      boolean canCheck) {

    static PaperFormAnswer of(SigningPack pack, SigningPack.Request request) {
      var form = request.paper();
      return form == null
          ? null
          : new PaperFormAnswer(
              form.kind(),
              form.signedOn(),
              form.version(),
              form.who() instanceof WhoSigns.Patient(var helper) ? helper : null,
              SignerAnswer.of(form.who(), form.isNamedLikePatient()),
              form.at(),
              form.by(),
              SignerCheckAnswer.of(form.check()),
              pack.canCheckSigner(request));
    }
  }

  private final PaperForms forms;
  private final PaperUploads uploads;
  private final SignerChecks checks;
  private final PaperFormSwitch paper;
  private final CurrentCaller caller;

  PaperFormResource(
      PaperForms forms,
      PaperUploads uploads,
      SignerChecks checks,
      PaperFormSwitch paper,
      CurrentCaller caller) {
    this.forms = forms;
    this.uploads = uploads;
    this.checks = checks;
    this.paper = paper;
    this.caller = caller;
  }

  /** It writes down which version this is, so it is no GET. */
  @POST
  @Path("print")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.PRINT_FORM, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "Everything that is on the paper. It is recorded, and counts as an opening of the Request. The same words and facts have the same version",
      content = @Content(schema = @Schema(implementation = PaperAnswer.class)))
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
          "not-allowed, practice-suspended, or practice-not-checked when nobody ever checked the practice",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description =
          "not-found, also for something of another practice, and when somebody else is signed in by now. Also while no form can be signed on paper here at all",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "request-changed, when it waits for no signature. Or entry-rejected or entry-twice, when Staff must correct an Old Practice first, or entry-rejected-signed or entry-twice-signed, when a part of the form is signed already, so that they can only close the Request. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "opening-limit, when the person opened too many. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response printForm(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      PressedRequest pressed) {
    onlyHere(practice, pressed(pressed));
    return switch (forms.print(caller.scope(), caller.signedIn(), request)) {
      case PaperPrintResult.Printed printed -> Response.ok(PaperAnswer.of(printed)).build();
      case PaperPrintResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case PaperPrintResult.NotWaiting() -> throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case PaperPrintResult.Rejected(var isFrozen) ->
          throw new ProblemException(
              isFrozen ? ProblemCode.ENTRY_REJECTED_SIGNED : ProblemCode.ENTRY_REJECTED);
      case PaperPrintResult.SameTwice(var isFrozen) ->
          throw new ProblemException(
              isFrozen ? ProblemCode.ENTRY_TWICE_SIGNED : ProblemCode.ENTRY_TWICE);
      case PaperPrintResult.Limit(var nextAt) -> SigningPackResource.openingLimit(nextAt);
    };
  }

  /**
   * It says nothing about the Patient, so nobody is recorded as having opened the Request. The page
   * also asks by itself.
   */
  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "How far the scan is",
      content = @Content(schema = @Schema(implementation = ScanAnswer.class)))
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
      description = "not-found, also for something of another practice",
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
  public Response seePaperForm(
      @PathParam("practice") UUID practice, @PathParam("request") UUID request) {
    onlyOwn(practice);
    return uploads
        .see(by(request))
        .map(scan -> Response.ok(ScanAnswer.of(scan, paper.isOn())).build())
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_FOUND));
  }

  /** The name is never stored: only its ending says something here. */
  @POST
  @Path("files/add")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ATTACH_PAPER_FORM, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "It is written down, and can be sent part by part. It takes the place of the one before. A repeat gives the same file",
      content = @Content(schema = @Schema(implementation = UploadResource.AddedAnswer.class)))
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
      description =
          "not-found, also for something of another practice, and when somebody else is signed in by now. Or when this press added a file that is gone. Also while no form can be signed on paper here at all",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "files-closed, when the Request waits for no signature any more, or uploads-off, when no file can be sent here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "422",
      description = "file-refused, and why. The one before is still there",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "429",
      description = "upload-limit, and when another one can be attached",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response attachPaperForm(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      AttachRequest asked) {
    var added = ProblemException.unlessPresent(asked);
    onlyHere(practice, added.pressedBy());
    return answer(
        uploads.add(
            by(request),
            new NewUpload(
                ProblemException.unlessPresent(added.press()),
                ProblemException.unlessPresent(added.name()),
                ProblemException.unlessPresent(added.size()),
                ProblemException.unlessPresent(added.modified()))));
  }

  /** For a file that somebody chose again, after its upload had stopped. */
  @POST
  @Path("files/{file}/continue")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ATTACH_PAPER_FORM, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "No part that was compared differs, so it goes on",
      content = @Content(schema = @Schema(implementation = UploadResource.ContinuedAnswer.class)))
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
      description =
          "not-found, for a file that isn't the one of this Request, or not any more, and when somebody else is signed in by now. Also while no form can be signed on paper here at all",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "file-changed, when a part has another content than before. Or files-closed, when the Request waits for no signature any more, or uploads-off, when no file can be sent here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or the store doesn't answer. The page tries again",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response continuePaperForm(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      @PathParam("file") UUID file,
      ContinueScanRequest asked) {
    var again = ProblemException.unlessPresent(asked);
    onlyHere(practice, again.pressedBy());
    return answer(
        uploads.goOn(
            by(request),
            file,
            UploadResource.checksums(ProblemException.unlessPresent(again.parts()))));
  }

  /** The address is an answer and never a redirect, so it is in no history of a browser. */
  @POST
  @Path("files/{file}/part")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.ATTACH_PAPER_FORM, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "Where to send this part, with exactly this content",
      content = @Content(schema = @Schema(implementation = UploadResource.PartAnswer.class)))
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
      description =
          "not-found, for a file that isn't the one of this Request, or not any more, and when somebody else is signed in by now. Also while no form can be signed on paper here at all",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "file-changed, when this part had another content before, or file-stuck, when its parts were sent too often. Or files-closed, when the Request waits for no signature any more, or uploads-off, when no file can be sent here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or the store doesn't answer. The page tries again",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response addressOfPaperPart(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      @PathParam("file") UUID file,
      ScanPartRequest asked) {
    var part = ProblemException.unlessPresent(asked);
    onlyHere(practice, part.pressedBy());
    return answer(
        uploads.sign(
            by(request),
            file,
            ProblemException.unlessPresent(part.number()),
            UploadResource.checksum(part.checksum())));
  }

  /** Only the store knows whether everything has arrived, so it is asked. */
  @POST
  @Path("files/{file}/finish")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.ATTACH_PAPER_FORM, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "204",
      description = "All of it has arrived, now or before. That is recorded once")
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
      description =
          "not-found, for a file that isn't the one of this Request, or not any more, and when somebody else is signed in by now. Also while no form can be signed on paper here at all",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "parts-missing, with those that must be sent. Or files-closed, when the Request waits for no signature any more, or uploads-off, when no file can be sent here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long or the store doesn't answer. The page tries again",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response finishPaperForm(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      @PathParam("file") UUID file,
      PressedRequest pressed) {
    onlyHere(practice, pressed(pressed));
    return answer(uploads.finish(by(request), file));
  }

  /** Before somebody confirmed it. What was confirmed stays. */
  @POST
  @Path("files/{file}/remove")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.ATTACH_PAPER_FORM, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(responseCode = "204", description = "It is gone, now or before")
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
      description =
          "not-found, also for something of another practice, and when somebody else is signed in by now. Also while no form can be signed on paper here at all",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "files-closed, when the Request waits for no signature any more, or uploads-off, when no file can be sent here yet",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = UploadProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response removePaperForm(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      @PathParam("file") UUID file,
      PressedRequest pressed) {
    onlyHere(practice, pressed(pressed));
    return answer(uploads.remove(by(request), file));
  }

  /**
   * Records who opened it, so it is no GET. It is only ever to be saved, or drawn by the page: no
   * browser shows it at our own address.
   */
  @POST
  @Path("look")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_OCTET_STREAM)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "The scan that waits, or the one that was confirmed. Each time counts as an opening of the Request",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_OCTET_STREAM,
              schema = @Schema(type = SchemaType.STRING, format = "binary")))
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
      description =
          "not-found, also for something of another practice, and when somebody else is signed in by now, and when there is no scan that passed its checks",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "signed-form-changed, when what is stored isn't what was confirmed. The Super Admin knows",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "opening-limit, when the person opened too many. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = RequestLimitProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when the store doesn't answer, too many read at once or it takes too long. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response lookAtPaperForm(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      PressedRequest pressed) {
    onlyOwnPage(practice, pressed(pressed));
    return switch (forms.look(caller.scope(), caller.signedIn(), request)) {
      case PaperLookResult.Opened(var reference, var kind, var content) ->
          ScanFile.of(reference, kind, content);
      case PaperLookResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case PaperLookResult.Changed() -> throw new ProblemException(ProblemCode.SIGNED_FORM_CHANGED);
      case PaperLookResult.Limit(var nextAt) -> SigningPackResource.openingLimit(nextAt);
    };
  }

  /** Nobody here checks who signed. Somebody of the practice says what stands on the paper. */
  @POST
  @Path("confirm")
  @Consumes(MediaType.APPLICATION_JSON)
  @Access(action = Action.ATTACH_PAPER_FORM, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "204",
      description =
          "It is the Signed Form of this Request now, and of no other one. Also when the same was said before")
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
      description =
          "not-found, also for something of another practice, and when somebody else is signed in by now. Also while no form can be signed on paper here at all",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "paper-version, and why, when the paper doesn't say what the form says now. Or form-signed, when somebody signed on a screen meanwhile, request-changed, files-changed, entry-rejected or entry-twice. Nothing was confirmed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PaperProblem.class)))
  @APIResponse(
      responseCode = "422",
      description =
          "paper-wrong, with everything that must be corrected. Nothing was confirmed, and what was typed is written nowhere",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = PaperProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when the store doesn't answer or it takes too long. Nothing was confirmed, and the scan is still there",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response confirmPaperForm(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      ConfirmPaperRequest asked) {
    var said = ProblemException.unlessPresent(asked);
    onlyHere(practice, said.pressedBy());
    return switch (forms.confirm(caller.scope(), caller.signedIn(), request, said.typed())) {
      case PaperConfirmResult.Confirmed() -> Response.noContent().build();
      case PaperConfirmResult.NotFound() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case PaperConfirmResult.Closed() -> throw new ProblemException(ProblemCode.REQUEST_CHANGED);
      case PaperConfirmResult.SignedOnScreen() ->
          throw new ProblemException(ProblemCode.FORM_SIGNED);
      case PaperConfirmResult.Rejected() -> throw new ProblemException(ProblemCode.ENTRY_REJECTED);
      case PaperConfirmResult.SameTwice() -> throw new ProblemException(ProblemCode.ENTRY_TWICE);
      case PaperConfirmResult.FilesChanged() ->
          throw new ProblemException(ProblemCode.FILES_CHANGED);
      case PaperConfirmResult.WrongVersion(var why, var newest) ->
          problem(ProblemCode.PAPER_VERSION, null, null, why, newest);
      case PaperConfirmResult.Wrong(var onPaper, var signer) ->
          problem(ProblemCode.PAPER_WRONG, onPaper, signer, null, null);
    };
  }

  /** As for a form on a screen, and only for this Request. */
  @POST
  @Path("signer-check")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.CHECK_SIGNER, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "It is recorded. Also when the same person said the same before",
      content =
          @Content(schema = @Schema(implementation = SignerCheckResource.SignerCheckAnswer.class)))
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
      description =
          "not-found, also for something of another practice, and when somebody else is signed in by now, and when nobody signed this Request on paper for the Patient",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "signer-check-changed, when somebody recorded something since the page was loaded, pack-sent or pack-ended. Nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "422",
      description = "signer-check-wrong. Nothing was saved, and what was typed is written nowhere",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = SignerCheckResource.SignerCheckProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when it takes too long. Then nothing was saved",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response recordPaperSignerCheck(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      SignerCheckResource.SignerCheckRequest asked) {
    var typed = ProblemException.unlessPresent(asked);
    onlyOwnPage(practice, typed.typedBy());
    return SignerCheckResource.answer(
        checks.recordForPaper(
            caller.scope(),
            caller.signedIn(),
            request,
            ProblemException.unlessPresent(typed.version()),
            ProblemException.unlessPresent(typed.seen())));
  }

  private static String pressed(PressedRequest pressed) {
    return ProblemException.unlessPresent(pressed).pressedBy();
  }

  private Attaching by(UUID request) {
    return new Attaching(caller.scope(), caller.signedIn(), request);
  }

  private static Response answer(UploadResult result) {
    // Whoever is signed in, but not in the practice of this Request.
    if (result instanceof UploadResult.NotOpen) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    return UploadResource.answer(result);
  }

  private static Response problem(
      ProblemCode problem,
      Set<WrongPaper> wrong,
      Set<WrongSigner> who,
      WhyVersion why,
      Integer newest) {
    return Response.status(problem.status())
        .type(Problem.MEDIA_TYPE)
        .entity(
            new PaperProblem(
                "about:blank", problem.status(), problem.code(), wrong, who, why, newest))
        .build();
  }

  /** What prints, attaches or confirms, and isn't possible everywhere. */
  private void onlyHere(UUID practice, String email) {
    onlyOwn(practice);
    if (!paper.isOn()) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
    onlyTypedBy(email);
  }

  /** What is also possible for a form that was confirmed before. */
  private void onlyOwnPage(UUID practice, String email) {
    onlyOwn(practice);
    onlyTypedBy(email);
  }

  /** An old page can belong to somebody else. */
  private void onlyTypedBy(String email) {
    if (!caller.session().email().equals(ProblemException.unlessPresent(email))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
