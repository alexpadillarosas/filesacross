package com.filesacross.server.visitor;

import com.filesacross.core.files.FileKind;
import com.filesacross.core.files.UploadSwitch;
import com.filesacross.core.gate.Action;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentLinkVisitor;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.files.ScanFile;
import com.filesacross.server.visitor.LinkResource.AskingPracticeAnswer;
import com.filesacross.server.visitor.LinkResource.LinkProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.requests.AnswerKind;
import com.filesacross.transfers.requests.Authority;
import com.filesacross.transfers.requests.FormCopy;
import com.filesacross.transfers.requests.PatientDetails;
import com.filesacross.transfers.requests.ReminderChoice;
import com.filesacross.transfers.requests.SentCopy;
import com.filesacross.transfers.requests.SentRequest;
import com.filesacross.transfers.requests.SentRequests;
import com.filesacross.transfers.requests.SentScan;
import com.filesacross.transfers.requests.WhoSigns;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.enums.SchemaType;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The Request behind an Upload Link that is open in this browser: the only calls with such a link
 * that say something about the Patient. What can be answered instead of sending the Record goes to
 * {@link AnswerResource}. They never say or hint that there are other Old Practices.
 *
 * <p>All are a POST, so no typed address, no history of a browser and no program that loads pages
 * ahead can reach them.
 */
@Path("/api/visitor/links")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class SentRequestResource {

  private static final String PDF = "application/pdf";

  /**
   * @param phone as people write it. Left out when there is only an email address, and the other
   *     way round
   */
  @Schema(
      name = "SentPatient",
      requiredProperties = {"name", "dateOfBirth"})
  public record PatientAnswer(
      String name, LocalDate dateOfBirth, String previousName, String phone, String email) {

    private static PatientAnswer of(PatientDetails patient) {
      return new PatientAnswer(
          patient.name(),
          patient.dateOfBirth(),
          patient.previousName(),
          patient.phone(),
          patient.email());
    }
  }

  /**
   * @param words only when the authority is another one, in the words of whoever signed
   */
  @Schema(
      name = "SentSigner",
      requiredProperties = {"name", "authority"})
  public record SignerAnswer(
      String name, Authority authority, String words, String phone, String email) {

    private static SignerAnswer of(WhoSigns who) {
      return who instanceof WhoSigns.SomeoneElse one
          ? new SignerAnswer(one.name(), one.authority(), one.words(), one.phone(), one.email())
          : null;
    }
  }

  /** What a line of the form is. */
  public enum LineKind {
    HEADING,
    PARAGRAPH,
    /** With a label. */
    DETAIL,
    /** Only strokes. */
    DRAWING
  }

  /**
   * @param strokes each one is x, y, x, y and so on, in a field of 1000 by 400
   */
  @Schema(name = "SentFormLine", requiredProperties = "kind")
  public record LineAnswer(LineKind kind, String label, String text, List<List<Integer>> strokes) {

    private static LineAnswer of(FormCopy.Line line) {
      return switch (line) {
        case FormCopy.Heading(var text) -> new LineAnswer(LineKind.HEADING, null, text, null);
        case FormCopy.Paragraph(var text) -> new LineAnswer(LineKind.PARAGRAPH, null, text, null);
        case FormCopy.Detail(var label, var value) ->
            new LineAnswer(LineKind.DETAIL, label, value, null);
        case FormCopy.Drawing(var signature) ->
            new LineAnswer(LineKind.DRAWING, null, null, signature.strokes());
      };
    }
  }

  /**
   * The copy of this Old Practice, word for word as it was signed.
   *
   * @param oldPractice whose copy it is
   * @param printable whether the PDF can show every letter. Otherwise it has a box for some, or
   *     there is none at this moment
   * @param sameAs the name that we have for this Old Practice, when the form has another one. Left
   *     out otherwise
   */
  @Schema(
      name = "SentForm",
      requiredProperties = {"oldPractice", "lines", "printable"})
  public record FormAnswer(
      String oldPractice, List<LineAnswer> lines, boolean printable, String sameAs) {

    private static FormAnswer of(SentRequest.Form form) {
      return form == null
          ? null
          : new FormAnswer(
              form.oldPractice(),
              form.copy().lines().stream().map(LineAnswer::of).toList(),
              form.isPrintable(),
              form.sameAs());
    }
  }

  /**
   * A form that somebody signed on paper. What it says was typed by somebody of the practice that
   * asks, who also looked at the scan. Another call gives the scan itself.
   *
   * @param oldPractice whose form it is
   * @param signedOn the day beside the signature
   * @param size in bytes
   * @param sameAs as for a form on a screen
   */
  @Schema(
      name = "SentPaperForm",
      requiredProperties = {"oldPractice", "signedOn", "kind", "size"})
  public record PaperAnswer(
      String oldPractice, LocalDate signedOn, FileKind kind, int size, String sameAs) {

    private static PaperAnswer of(SentRequest.Paper paper) {
      return paper == null
          ? null
          : new PaperAnswer(
              paper.oldPractice(), paper.signedOn(), paper.kind(), paper.size(), paper.sameAs());
    }
  }

  /** Whether the Signed Form can be shown. */
  public enum FormState {
    READY,
    /** It can't be read at this moment. Trying again helps. */
    NOT_NOW,
    /**
     * It can't be shown, and trying again doesn't help. What is stored isn't what was signed, we
     * can't read it, or nothing says who signed. Then nothing is said about the Patient.
     */
    CHANGED
  }

  /**
   * When this Old Practice can be reminded because it wants that. All of these are days there, and
   * nothing here says what the practice that asks does with reminders.
   *
   * @param first that can be chosen
   * @param last that can be chosen
   * @param chosen what somebody chose here. Left out without that, and once it is over
   * @param comesOn the weekday on which that email comes. Left out as above
   */
  @Schema(
      name = "ChosenReminder",
      requiredProperties = {"first", "last"})
  public record ReminderAnswer(
      LocalDate first, LocalDate last, LocalDate chosen, LocalDate comesOn) {

    static ReminderAnswer of(ReminderChoice choice) {
      return choice == null
          ? null
          : new ReminderAnswer(choice.first(), choice.last(), choice.chosen(), choice.comesOn());
    }
  }

  /**
   * What is still missing, in the words of whoever asks. It can name the Patient.
   *
   * @param at when they asked
   */
  @Schema(
      name = "AskedFiles",
      requiredProperties = {"message", "at"})
  public record AskedAnswer(String message, Instant at) {

    private static AskedAnswer of(SentRequest.Asked asked) {
      return asked == null ? null : new AskedAnswer(asked.message(), asked.at());
    }

    /** Never the message, because this can get into a log. */
    @Override
    public String toString() {
      return "Asked at " + at;
    }
  }

  /**
   * Files that the practice which asks can't use, because they may belong to somebody else. Nobody
   * can open them any more.
   *
   * @param files in the order in which the page lists them, never empty
   * @param deletedOn the day on which the last of them is deleted. Left out when all of them are
   */
  @Schema(name = "FilesToSendAgain", requiredProperties = "files")
  public record ReplaceAnswer(List<ReplacedFileAnswer> files, LocalDate deletedOn) {

    private static ReplaceAnswer of(SentRequest.Replace replace) {
      return replace == null
          ? null
          : new ReplaceAnswer(
              replace.files().stream().map(ReplacedFileAnswer::of).toList(), replace.deletedOn());
    }
  }

  /**
   * @param number of the file among those that were sent
   * @param day on which it was sent
   * @param name as its sender wrote it. Left out when this link went to another mailbox than the
   *     one that the file came from, and once the file is deleted
   */
  @Schema(
      name = "FileToSendAgain",
      requiredProperties = {"number", "day"})
  public record ReplacedFileAnswer(int number, LocalDate day, String name) {

    private static ReplacedFileAnswer of(SentRequest.ToReplace file) {
      return new ReplacedFileAnswer(file.number(), file.day(), file.name());
    }

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "File " + number + " of " + day;
    }
  }

  /**
   * @param answer what somebody answered and still counts. Left out without one, and never with
   *     what they wrote
   * @param answers what can be answered now
   * @param reminder left out when nobody can choose a day for one
   * @param usbRefused whether the practice asks for no USB sticks
   * @param software the program of the practice that asks, as it wrote that itself
   * @param patient left out only when the form can't be shown
   * @param helper the name of whoever helped the Patient to sign. Left out when nobody did
   * @param signer left out when the Patient signed
   * @param form left out unless it is ready, and for one on paper
   * @param paper left out unless it was signed on paper. Then the state says "ready", and only
   *     opening the scan shows whether it still is what was confirmed
   * @param asked left out when only the Record was asked for, and when the form can't be shown
   * @param replace which files must be sent again. Left out without any, and as above
   * @param uploads whether files can be sent on the page. Then only another call says more
   */
  @Schema(
      name = "LinkedRequest",
      requiredProperties = {
        "reference",
        "urgent",
        "practice",
        "answers",
        "usbRefused",
        "formState",
        "uploads"
      })
  public record SentRequestAnswer(
      String reference,
      boolean urgent,
      AskingPracticeAnswer practice,
      AnswerKind answer,
      List<AnswerKind> answers,
      ReminderAnswer reminder,
      boolean usbRefused,
      FormState formState,
      String software,
      PatientAnswer patient,
      String helper,
      SignerAnswer signer,
      FormAnswer form,
      AskedAnswer asked,
      ReplaceAnswer replace,
      PaperAnswer paper,
      boolean uploads) {

    private static SentRequestAnswer of(SentRequest request, boolean isUploadOn) {
      var practice = new AskingPracticeAnswer(request.practiceName(), request.practicePhone());
      var shown = request.shown();
      return shown == null
          ? new SentRequestAnswer(
              request.reference(),
              request.isUrgent(),
              practice,
              request.answer(),
              request.possible(),
              ReminderAnswer.of(request.reminder()),
              request.isUsbRefused(),
              FormState.CHANGED,
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              null,
              false)
          : new SentRequestAnswer(
              request.reference(),
              request.isUrgent(),
              practice,
              request.answer(),
              request.possible(),
              ReminderAnswer.of(request.reminder()),
              request.isUsbRefused(),
              shown.form() == null && shown.paper() == null ? FormState.NOT_NOW : FormState.READY,
              shown.software(),
              PatientAnswer.of(shown.patient()),
              shown.who() instanceof WhoSigns.Patient(var helper) ? helper : null,
              SignerAnswer.of(shown.who()),
              FormAnswer.of(shown.form()),
              AskedAnswer.of(shown.asked()),
              ReplaceAnswer.of(shown.replace()),
              PaperAnswer.of(shown.paper()),
              isUploadOn);
    }
  }

  private final SentRequests requests;
  private final CurrentLinkVisitor visitor;
  private final UploadSwitch uploads;

  SentRequestResource(SentRequests requests, CurrentLinkVisitor visitor, UploadSwitch uploads) {
    this.requests = requests;
    this.visitor = visitor;
    this.uploads = uploads;
  }

  /** It can take some seconds, because the Signed Form is read and compared each time. */
  @POST
  @Path("{link}/request")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_WHAT_WAS_SENT, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "The Request, with the copy of the Signed Form for this Old Practice",
      content = @Content(schema = @Schema(implementation = SentRequestAnswer.class)))
  @APIResponse(
      responseCode = "401",
      description =
          "not-signed-in, when the link isn't open in this browser any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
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
  public SentRequestAnswer seeSentRequest(@PathParam("link") UUID link) {
    return requests
        .see(visitor.visit(), visitor.token())
        .map(request -> SentRequestAnswer.of(request, uploads.isOn()))
        .orElseThrow(() -> new ProblemException(ProblemCode.NOT_SIGNED_IN));
  }

  /** Recorded in the History, before the file leaves. */
  @POST
  @Path("{link}/signed-form")
  @Produces(PDF)
  @Access(action = Action.DOWNLOAD_WHAT_WAS_SIGNED, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "The copy of the Signed Form for this Old Practice, to print or to file",
      content =
          @Content(mediaType = PDF, schema = @Schema(type = SchemaType.STRING, format = "binary")))
  @APIResponse(
      responseCode = "401",
      description =
          "not-signed-in, when the link isn't open in this browser any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, for what is no ID",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "signed-form-changed, when the form can't be shown, whatever the reason: what is stored isn't what was signed, it can't be read, or nothing says who signed",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "copy-limit, when it was downloaded too often. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = LinkProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when the store doesn't answer, the PDF can't be made or it takes too long. No download was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response downloadSignedForm(@PathParam("link") UUID link) {
    return switch (requests.copy(visitor.visit(), visitor.token())) {
      case SentCopy.Made(var reference, var pdf) ->
          Response.ok(pdf, PDF)
              .header(
                  HttpHeaders.CONTENT_DISPOSITION,
                  "attachment; filename=\"signed-form-%s.pdf\"".formatted(reference))
              .build();
      case SentCopy.NotOpen() -> throw new ProblemException(ProblemCode.NOT_SIGNED_IN);
      case SentCopy.Changed() -> throw new ProblemException(ProblemCode.SIGNED_FORM_CHANGED);
      case SentCopy.Limit(var nextAt) -> limit(nextAt);
    };
  }

  /**
   * The scan of a form that somebody signed on paper. Recorded in the History, before it leaves. It
   * is only ever to be saved, or drawn by the page.
   */
  @POST
  @Path("{link}/paper-form")
  @Produces(MediaType.APPLICATION_OCTET_STREAM)
  @Access(action = Action.DOWNLOAD_WHAT_WAS_SIGNED, signIn = SignIn.LINK_VISITOR)
  @APIResponse(
      responseCode = "200",
      description = "The scan, as it was confirmed",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_OCTET_STREAM,
              schema = @Schema(type = SchemaType.STRING, format = "binary")))
  @APIResponse(
      responseCode = "401",
      description =
          "not-signed-in, when the link isn't open in this browser any more, whatever the reason",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "404",
      description = "not-found, for what is no ID",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "409",
      description =
          "signed-form-changed, when what is stored isn't what was confirmed, or nobody signed on paper",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  @APIResponse(
      responseCode = "429",
      description = "copy-limit, when it was opened too often. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = LinkProblem.class)))
  @APIResponse(
      responseCode = "503",
      description =
          "database-unavailable, or temporarily-unavailable when the store doesn't answer, too many read at once or it takes too long. Nothing was recorded",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response openPaperForm(@PathParam("link") UUID link) {
    return switch (requests.scan(visitor.visit(), visitor.token())) {
      case SentScan.Opened(var reference, var kind, var content) ->
          ScanFile.of(reference, kind, content);
      case SentScan.NotOpen() -> throw new ProblemException(ProblemCode.NOT_SIGNED_IN);
      case SentScan.Changed() -> throw new ProblemException(ProblemCode.SIGNED_FORM_CHANGED);
      case SentScan.Limit(var nextAt) -> limit(nextAt);
    };
  }

  private static Response limit(Instant nextAt) {
    var problem = ProblemCode.COPY_LIMIT;
    return Response.status(problem.status())
        .type(Problem.MEDIA_TYPE)
        .entity(new LinkProblem("about:blank", problem.status(), problem.code(), null, nextAt))
        .build();
  }
}
