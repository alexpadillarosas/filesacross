package com.filesacross.server.staff;

import com.filesacross.core.access.Grants.EndReason;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.files.Compared;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.SigningDevice;
import com.filesacross.core.history.History;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.CurrentCaller;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.staff.DirectoryResource.AskedOldPracticeAnswer;
import com.filesacross.server.staff.DirectoryResource.OldPracticeAnswer;
import com.filesacross.server.staff.NeedsYouResource.NeedAnswer;
import com.filesacross.server.staff.PaperFormResource.PaperFormAnswer;
import com.filesacross.server.staff.PatientCheckResource.PatientCheckAnswer;
import com.filesacross.server.staff.RequestNoteResource.NoteAnswer;
import com.filesacross.server.staff.SignedFormResource.SignedFormAnswer;
import com.filesacross.server.staff.SigningPackResource.RequestLimitProblem;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.ProblemCode;
import com.filesacross.server.web.ProblemException;
import com.filesacross.transfers.directory.DirectoryEntry;
import com.filesacross.transfers.requests.AddressNews;
import com.filesacross.transfers.requests.AnswerKind;
import com.filesacross.transfers.requests.CallAbout;
import com.filesacross.transfers.requests.CloseChoice;
import com.filesacross.transfers.requests.ClosedReason;
import com.filesacross.transfers.requests.DeliveryKind;
import com.filesacross.transfers.requests.EndNotices.Telling;
import com.filesacross.transfers.requests.EndNotices.Told;
import com.filesacross.transfers.requests.EndedMeanwhile;
import com.filesacross.transfers.requests.ExistingRequest;
import com.filesacross.transfers.requests.FormEmailProblem;
import com.filesacross.transfers.requests.FormProblem;
import com.filesacross.transfers.requests.FoundRequests;
import com.filesacross.transfers.requests.GivenAnswer;
import com.filesacross.transfers.requests.HistoryActor;
import com.filesacross.transfers.requests.HistoryPart;
import com.filesacross.transfers.requests.LinkState;
import com.filesacross.transfers.requests.ListedRequest;
import com.filesacross.transfers.requests.MissingForSending;
import com.filesacross.transfers.requests.Need;
import com.filesacross.transfers.requests.NoExtension;
import com.filesacross.transfers.requests.NoReminder;
import com.filesacross.transfers.requests.NotReopened;
import com.filesacross.transfers.requests.NotSent;
import com.filesacross.transfers.requests.OpenMark;
import com.filesacross.transfers.requests.OpenRequestsNow;
import com.filesacross.transfers.requests.OpenResult;
import com.filesacross.transfers.requests.OpenedRequest;
import com.filesacross.transfers.requests.Openings;
import com.filesacross.transfers.requests.PackPart;
import com.filesacross.transfers.requests.PatientCheckKind;
import com.filesacross.transfers.requests.PatientMessage;
import com.filesacross.transfers.requests.PatientMessages;
import com.filesacross.transfers.requests.ReceiptKind;
import com.filesacross.transfers.requests.RecordDownloads;
import com.filesacross.transfers.requests.RequestEvent;
import com.filesacross.transfers.requests.RequestHistoryEntry;
import com.filesacross.transfers.requests.RequestPage;
import com.filesacross.transfers.requests.RequestPage.OpenOrFinished;
import com.filesacross.transfers.requests.RequestPage.Place;
import com.filesacross.transfers.requests.Requests;
import com.filesacross.transfers.requests.ReturnedWhy;
import com.filesacross.transfers.requests.Route;
import com.filesacross.transfers.requests.SearchQuestion;
import com.filesacross.transfers.requests.SearchQuestion.FoundPlace;
import com.filesacross.transfers.requests.SignedBy;
import com.filesacross.transfers.requests.SigningMethod;
import com.filesacross.transfers.requests.SigningPack;
import com.filesacross.transfers.requests.Status;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.QueryParam;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Year;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

/**
 * The Requests of a practice for its own people: the lists, and the page of one with its History.
 * Nothing here changes a Request: {@link RequestStopResource} and {@link RequestSendingResource}
 * do. As in {@link SigningPackResource}, no address says anything about a Patient.
 */
@Path("/api/staff/practices/{practice}/requests")
@Extension(name = "x-smallrye-profile-staff", value = "")
public class RequestResource {

  /**
   * Where a list goes on, exactly as the server gave it.
   *
   * @param appointment left out unless the list was at the coming appointments
   */
  @Schema(
      name = "RequestPlace",
      requiredProperties = {"day", "since", "id"})
  public record PlaceInList(LocalDate day, LocalDate appointment, Instant since, UUID id) {

    static PlaceInList of(Place place) {
      return place == null
          ? null
          : new PlaceInList(place.day(), place.appointment(), place.since(), place.id());
    }

    private Place place() {
      ProblemException.unlessPresent(id);
      var hasUsualYears =
          isUsual(ProblemException.unlessPresent(day))
              && (appointment == null || isUsual(appointment))
              && isUsual(ProblemException.unlessPresent(since));
      if (!hasUsualYears) {
        throw new ProblemException(ProblemCode.BAD_REQUEST);
      }
      return new Place(day, appointment, since, id);
    }

    /** The database knows fewer years than Java. */
    private static boolean isUsual(LocalDate date) {
      return date.getYear() > 0 && date.getYear() < 10_000;
    }

    private static boolean isUsual(Instant moment) {
      return moment.isAfter(Instant.EPOCH)
          && moment.isBefore(Year.of(9999).atDay(1).atStartOfDay().toInstant(ZoneOffset.UTC));
    }
  }

  /**
   * @param after left out for the beginning
   */
  @Schema(requiredProperties = {"list"})
  public record RequestListQuestion(OpenOrFinished list, PlaceInList after) {}

  /**
   * The Old Practice in a list, or as a form names it.
   *
   * @param state left out when its Patient only wrote which one it is
   */
  @Schema(
      name = "ListedOldPractice",
      requiredProperties = {"name", "suburb"})
  public record ListedOldPracticeAnswer(String name, String suburb, AustralianState state) {

    static ListedOldPracticeAnswer of(DirectoryEntry entry) {
      return new ListedOldPracticeAnswer(entry.name(), entry.suburb(), entry.state());
    }
  }

  /**
   * One Request in a list, with only what the list shows.
   *
   * @param patient the name
   * @param status left out when this version doesn't know it
   * @param closedReason only of a closed one
   * @param since when it got its status
   * @param days since then, by the calendar of the practice
   * @param aboutToLeave whether somebody pressed "Send" and it hasn't left
   * @param emailState what is known of the newest email, only as long as it is sent
   * @param locked whether its link was locked after too many wrong codes
   * @param onHold whether its link waits for a decision about the Old Practice
   * @param hasNotes whether somebody of the practice wrote one that is still there
   * @param addressNews as on the page of the Request. Left out when the address is still right
   * @param toSendAgain whether the address is right now, and only somebody must send it again
   * @param namedAs the name that the Signed Form has for the Old Practice, when FilesAcross found
   *     that it is the same one under another name. Left out otherwise
   * @param rejected whether FilesAcross didn't accept the Old Practice. Left out otherwise
   * @param twice whether another Request of the same signature is for the same Old Practice under
   *     another name, so that Staff must close one. Left out otherwise
   * @param pausedUntil the day at the Old Practice on which the reminders go on. Left out when they
   *     aren't paused
   * @param askedOn the day on which the Old Practice wants to be reminded. Left out without one,
   *     and once that is done
   * @param linkEndsOn the day on which the time of its link is over, by the calendar of the
   *     practice. Left out as long as that is far away, and while it still moves
   * @param linkOver whether that moment has come, so that it closes by itself soon. Left out
   *     otherwise, also while the Old Practice still finishes
   * @param needsAction whether whoever asks has something to do about it in "Needs you"
   * @param callAgainOn the day at the practice on which a call comes back that somebody put off.
   *     Left out when none is put off
   */
  @Schema(
      name = "ListedRequest",
      requiredProperties = {
        "id",
        "reference",
        "patient",
        "oldPractice",
        "since",
        "days",
        "aboutToLeave",
        "locked",
        "onHold",
        "hasNotes",
        "toSendAgain",
        "needsAction"
      })
  public record ListedRequestAnswer(
      UUID id,
      String reference,
      String patient,
      ListedOldPracticeAnswer oldPractice,
      Status status,
      ClosedReason closedReason,
      Instant since,
      long days,
      LocalDate appointment,
      boolean aboutToLeave,
      EmailState emailState,
      boolean locked,
      boolean onHold,
      boolean hasNotes,
      AddressNews addressNews,
      boolean toSendAgain,
      String namedAs,
      Boolean rejected,
      Boolean twice,
      LocalDate pausedUntil,
      LocalDate askedOn,
      LocalDate linkEndsOn,
      Boolean linkOver,
      boolean needsAction,
      LocalDate callAgainOn) {

    static ListedRequestAnswer of(ListedRequest one) {
      var old = one.oldPractice();
      return new ListedRequestAnswer(
          one.id(),
          one.reference(),
          one.patient(),
          ListedOldPracticeAnswer.of(old),
          one.status(),
          one.reason(),
          one.since(),
          one.days(),
          one.appointment(),
          one.isAboutToLeave(),
          one.email(),
          one.isLocked(),
          one.isOnHold(),
          one.hasNotes(),
          one.addressNews(),
          one.isToSendAgain(),
          one.namedAs() == null ? null : one.namedAs().name(),
          old.isRejected() ? true : null,
          one.isTwice() ? true : null,
          one.pausedUntil(),
          one.askedOn(),
          one.linkEndsOn(),
          one.isLinkOver() ? true : null,
          one.needs().isAction(),
          one.needs().callAgainOn());
    }
  }

  /**
   * Stands for what is open now, and says nothing about it.
   *
   * @param mark another one as soon as anything changed that the lists show. Left out when there
   *     are too many to look at all of them again and again
   * @param askAgainSeconds after this time, the page asks whether it is still the same
   */
  @Schema(
      name = "OpenRequestsMark",
      requiredProperties = {"askAgainSeconds"})
  public record OpenMarkAnswer(String mark, long askAgainSeconds) {

    static OpenMarkAnswer of(OpenMark mark) {
      return mark == null ? null : new OpenMarkAnswer(mark.value(), mark.askAgain().toSeconds());
    }
  }

  /**
   * The Old Practice of an open Request.
   *
   * @param id of its entry, because two can have the same name
   * @param state left out when its Patient only wrote which one it is
   * @param typedIn only then: the form on which they wrote it. The ID is only known there, so
   *     another one on another form can have the same
   */
  @Schema(
      name = "OpenRequestPlace",
      requiredProperties = {"id", "name", "suburb"})
  public record OpenPlaceAnswer(
      UUID id, String name, String suburb, AustralianState state, UUID typedIn) {

    static OpenPlaceAnswer of(ListedRequest one) {
      var old = one.oldPractice();
      return new OpenPlaceAnswer(
          old.id(), old.name(), old.suburb(), old.state(), old.state() == null ? one.pack() : null);
    }
  }

  /**
   * One open Request, with only what the Map shows.
   *
   * @param patient the name
   * @param status left out when this version doesn't know it
   * @param aboutToLeave as in the list, and so are the next three
   * @param newestRound the number of the last time that something arrived. Left out unless the
   *     practice has it and nobody confirmed it. Only what is beside the Map shows it, and so is
   *     the next one
   * @param addedAt when the missing files were sent that are being checked. Left out without them
   */
  @Schema(
      name = "RequestOnMap",
      requiredProperties = {
        "id",
        "reference",
        "patient",
        "oldPractice",
        "aboutToLeave",
        "locked",
        "onHold",
        "needsAction"
      })
  public record OpenRequestAnswer(
      UUID id,
      String reference,
      String patient,
      OpenPlaceAnswer oldPractice,
      Status status,
      boolean aboutToLeave,
      boolean locked,
      boolean onHold,
      boolean needsAction,
      Integer newestRound,
      Instant addedAt) {

    static OpenRequestAnswer of(ListedRequest one) {
      return new OpenRequestAnswer(
          one.id(),
          one.reference(),
          one.patient(),
          OpenPlaceAnswer.of(one),
          one.status(),
          one.isAboutToLeave(),
          one.isLocked(),
          one.isOnHold(),
          one.needs().isAction(),
          one.newestRound() == 0 ? null : one.newestRound(),
          one.addedAt());
    }
  }

  /**
   * @param requests in the order of the list. Empty when there are too many for the Map
   * @param now without a mark when there are too many
   */
  @Schema(
      name = "OpenRequests",
      requiredProperties = {"requests", "now"})
  public record OpenRequestsAnswer(List<OpenRequestAnswer> requests, OpenMarkAnswer now) {

    static OpenRequestsAnswer of(OpenRequestsNow open) {
      return new OpenRequestsAnswer(
          open.requests().stream().map(OpenRequestAnswer::of).toList(),
          OpenMarkAnswer.of(open.mark()));
    }
  }

  /**
   * Requests whose time to be sent ran out while the practice was suspended.
   *
   * @param from when that began
   * @param to when it ended
   * @param signedUntil when the last one of them was signed
   */
  @Schema(
      name = "EndedMeanwhile",
      requiredProperties = {"from", "to", "count", "signedUntil"})
  public record EndedMeanwhileAnswer(Instant from, Instant to, int count, Instant signedUntil) {

    static EndedMeanwhileAnswer of(EndedMeanwhile ended) {
      return new EndedMeanwhileAnswer(
          ended.from(), ended.to(), ended.count(), ended.lastSignedAt());
    }
  }

  /**
   * @param next where the rest begins. Left out when this is the end
   * @param endedMeanwhile one for each suspension that ended some and isn't long over, the newest
   *     first. Only at the beginning of a list, and empty otherwise
   * @param now only at the beginning of the list of open ones, and not when there are too many.
   *     Left out otherwise
   * @param toSendAgain how many of all open ones only wait for somebody to send them again. As
   *     above
   */
  @Schema(
      name = "RequestList",
      requiredProperties = {"requests"})
  public record RequestListAnswer(
      List<ListedRequestAnswer> requests,
      PlaceInList next,
      List<EndedMeanwhileAnswer> endedMeanwhile,
      OpenMarkAnswer now,
      Integer toSendAgain) {

    static RequestListAnswer of(RequestPage page) {
      return new RequestListAnswer(
          page.requests().stream().map(ListedRequestAnswer::of).toList(),
          PlaceInList.of(page.next()),
          page.endedMeanwhile().stream().map(EndedMeanwhileAnswer::of).toList(),
          OpenMarkAnswer.of(page.refresh()),
          page.toSendAgain());
    }
  }

  /**
   * Where the answer of a search goes on, exactly as the server gave it.
   *
   * @param rank how well the last one fits
   * @param finished whether it was among the finished ones
   */
  @Schema(
      name = "FoundRequestPlace",
      requiredProperties = {"rank", "finished", "place"})
  public record PlaceInFound(int rank, boolean finished, PlaceInList place) {

    static PlaceInFound of(FoundPlace found) {
      return found == null
          ? null
          : new PlaceInFound(found.rank(), found.isFinished(), PlaceInList.of(found.place()));
    }

    private FoundPlace found() {
      return new FoundPlace(rank, finished, ProblemException.unlessPresent(place).place());
    }
  }

  /**
   * @param text a part of a name, or a Reference. Empty when only the statuses count
   * @param statuses only Requests with one of these. Empty for all
   * @param after left out for the beginning
   * @param rows how many at most, from 1 to 500. Left out for 50
   */
  @Schema(requiredProperties = {"text", "statuses"})
  public record RequestSearchQuestion(
      String text, Set<Status> statuses, PlaceInFound after, Integer rows) {

    SearchQuestion question() {
      var chosen = ProblemException.unlessPresent(statuses);
      var most = rows == null ? SearchQuestion.USUAL_ROWS : rows;
      if (chosen.stream().anyMatch(Objects::isNull)
          || most < 1
          || most > SearchQuestion.MOST_ROWS) {
        throw new ProblemException(ProblemCode.BAD_REQUEST);
      }
      return new SearchQuestion(
          ProblemException.unlessPresent(text), chosen, after == null ? null : after.found(), most);
    }

    /** Never the words, because they are the name of a Patient. */
    @Override
    public String toString() {
      return "RequestSearchQuestion " + statuses;
    }
  }

  /**
   * @param request as in the lists
   * @param similar whether it only has a word like one that was typed
   * @param byPreviousName whether a word that was typed fits only the previous name of the patient
   */
  @Schema(
      name = "FoundRequest",
      requiredProperties = {"request", "similar", "byPreviousName"})
  public record FoundRequestAnswer(
      ListedRequestAnswer request, boolean similar, boolean byPreviousName) {}

  /**
   * @param found the best ones first
   * @param next where the rest begins. Left out when this is the end
   * @param count of all that fit
   * @param tooShort whether it was too little to search for
   * @param tooLong whether it was too much
   * @param tooMany whether so many fit that none is shown
   * @param askAgainSeconds after this time, the page asks the same again
   */
  @Schema(
      name = "FoundRequests",
      requiredProperties = {"found", "count", "tooShort", "tooLong", "tooMany", "askAgainSeconds"})
  public record FoundRequestsAnswer(
      List<FoundRequestAnswer> found,
      PlaceInFound next,
      int count,
      boolean tooShort,
      boolean tooLong,
      boolean tooMany,
      long askAgainSeconds) {

    static FoundRequestsAnswer of(FoundRequests found) {
      return new FoundRequestsAnswer(
          found.requests().stream()
              .map(one ->
                  new FoundRequestAnswer(
                      ListedRequestAnswer.of(one.request()),
                      one.isSimilar(),
                      one.isByPreviousName()))
              .toList(),
          PlaceInFound.of(found.next()),
          found.count(),
          found.isTooShort(),
          found.isTooLong(),
          found.isTooMany(),
          found.askAgain().toSeconds());
    }
  }

  /**
   * @param page an ID made by the browser when somebody opens the page, and sent again by the same
   *     page. One that is missing or no ID counts as another opening
   * @param openedBy the email of whoever opened it, as the session said it. An old page can belong
   *     to somebody else
   */
  @Schema(requiredProperties = {"page", "openedBy"})
  public record OpenRequest(String page, String openedBy) {

    UUID pageId() {
      return idOf(page);
    }

    /** Null for anything but an ID as browsers write it. Java also takes 1-1-1-1-1. */
    static UUID idOf(String page) {
      try {
        var id = page == null ? null : UUID.fromString(page);
        return id != null && id.toString().equalsIgnoreCase(page) ? id : null;
      } catch (IllegalArgumentException _) {
        return null;
      }
    }
  }

  /**
   * As above, for the page that is open.
   *
   * @param before the last entry that is there, to get the ones before it
   */
  @Schema(requiredProperties = {"page", "openedBy", "before"})
  public record EarlierHistoryRequest(String page, String openedBy, UUID before) {}

  /**
   * What happened, and who did it.
   *
   * @param event left out when this version doesn't know it
   * @param actor as above
   * @param name of a person of the practice, also of one who left. Left out without one
   * @param from the status before. Left out for a new Request
   * @param choice what Staff chose as the reason for closing it. Left out without one, and never
   *     their own words
   * @param answer what the Old Practice answered. Left out without one, and never what it wrote
   * @param problem what the Patient said is wrong with the form. Left out without one
   * @param formEnded why the form was closed unsigned. Left out for everything else
   * @param wrongDates how many wrong dates of birth were given before that, never which. As above
   * @param files how many the Old Practice sent, or how many of them this is about, never which.
   *     Left out for everything else
   * @param sentAs whether it said that they are the full record or a summary. As above
   * @param refused why they weren't accepted. As above
   * @param returned why they aren't sent any more. As above
   * @param saidBy the name that somebody of the Old Practice typed who said whose files these are.
   *     Left out when nobody did, and for every other entry
   * @param method how it was signed. Left out for everything else
   * @param signedBy whether the Patient signed it. As above
   * @param device that a code or a form was for. As above, and when this version doesn't know it
   * @param checkBefore how the Patient had been checked, when that was changed or ended. As above
   * @param checkAfter how the Patient is checked since then. As above
   * @param notSent why it wasn't sent after somebody had pressed "Send". As above
   * @param dayBefore the last day to sign or to send it, before that was changed. As above
   * @param dayAfter the last day since then. As above
   * @param changed only which parts, never what they say
   * @param reminder which one with the same link it is about. As above
   * @param earlierSending whether it is about the email of a sending that wasn't the last one then
   * @param emailProblem what went wrong with the email with the form, or null
   * @param leftOut how many files were left out of what the practice got, or null
   * @param file the number of the one that was downloaded, or null. Never its name
   * @param round with which time something was received it came, or null
   * @param receipt which receipt never arrived, or null
   * @param blocked how many files were deleted that nobody could confirm, because a virus was found
   *     in them, or null
   * @param callTo whom somebody put off phoning, or null. The day is the one afterwards
   * @param told what somebody told the Patient, or whoever signed, on the phone, or what an email
   *     to them said or was to say, or null
   * @param notTold why that email told nobody, or null
   * @param version that stands on the form on paper that it is about, or null
   * @param route how the Record arrived, when that completed the Request, or null
   */
  @Schema(
      name = "RequestHistoryEntry",
      requiredProperties = {"id", "at", "changed", "earlierSending"})
  public record HistoryEntryAnswer(
      UUID id,
      RequestEvent event,
      Instant at,
      HistoryActor actor,
      String name,
      Status from,
      Status to,
      ClosedReason closedReason,
      CloseChoice choice,
      AnswerKind answer,
      FormProblem problem,
      EndReason formEnded,
      Integer wrongDates,
      Integer files,
      DeliveryKind sentAs,
      RefusedWhy refused,
      ReturnedWhy returned,
      String saidBy,
      SigningMethod method,
      SignedBy signedBy,
      SigningDevice device,
      PatientCheckKind checkBefore,
      PatientCheckKind checkAfter,
      NotSent notSent,
      LocalDate dayBefore,
      LocalDate dayAfter,
      List<PackPart> changed,
      Integer reminder,
      boolean earlierSending,
      FormEmailProblem emailProblem,
      Integer leftOut,
      Integer file,
      Integer round,
      ReceiptKind receipt,
      Integer blocked,
      CallAbout callTo,
      PatientMessage told,
      PatientMessages.NotTold notTold,
      Integer version,
      Route route) {

    /** Never a name, because this can get into a log. */
    @Override
    public String toString() {
      return "HistoryEntryAnswer " + id + " " + event;
    }

    static HistoryEntryAnswer of(RequestHistoryEntry entry) {
      return new HistoryEntryAnswer(
          entry.id(),
          entry.event(),
          entry.at(),
          entry.actor(),
          entry.actorName(),
          entry.from(),
          entry.to(),
          entry.reason(),
          entry.choice(),
          entry.answer(),
          entry.problem(),
          entry.ended(),
          entry.wrongDates(),
          entry.files(),
          entry.sentAs(),
          entry.refused(),
          entry.returned(),
          entry.saidBy(),
          entry.method(),
          entry.signedBy(),
          entry.device(),
          entry.checkBefore(),
          entry.checkAfter(),
          entry.notSent(),
          entry.dayBefore(),
          entry.dayAfter(),
          entry.changed(),
          entry.reminder(),
          entry.isEarlierSending(),
          entry.emailProblem(),
          entry.leftOut(),
          entry.file(),
          entry.round(),
          entry.receipt(),
          entry.blocked(),
          entry.callTo(),
          entry.told(),
          entry.notTold(),
          entry.version(),
          entry.route());
    }
  }

  /**
   * What somebody must know before ending a Request.
   *
   * @param others how many other Requests of the same signature go on
   * @param keptDays how long it stays when it ends unsigned. Afterwards it is deleted
   * @param canWithdraw false when it can only be closed
   * @param telling what the Old Practice will hear: nothing, an email, or only what somebody says
   *     on the phone. It goes back with the button
   * @param onWithdrawal what the patient, or whoever signed, hears when it is withdrawn now. Left
   *     out when it can only be closed. Neither of the two goes back with the button
   * @param onClosing the same when it is closed
   * @param reopening whether it can be opened again when somebody closes it now
   */
  @Schema(
      name = "RequestStop",
      requiredProperties = {"others", "keptDays", "canWithdraw", "telling", "reopening"})
  public record StopAnswer(
      int others,
      int keptDays,
      boolean canWithdraw,
      Telling telling,
      PersonToldAnswer onWithdrawal,
      PersonToldAnswer onClosing,
      ReopeningAnswer reopening) {

    static StopAnswer of(OpenedRequest.Stop stop) {
      return stop == null
          ? null
          : new StopAnswer(
              stop.others(),
              stop.keptDays(),
              stop.canWithdraw(),
              stop.telling(),
              PersonToldAnswer.of(stop.onWithdrawal()),
              PersonToldAnswer.of(stop.onClosing()),
              ReopeningAnswer.of(stop.reopening()));
    }
  }

  /**
   * How a person hears of what somebody is about to do.
   *
   * @param telling by an email, or in a call that somebody of the practice makes
   * @param reader the patient, or whoever signed or was going to
   */
  @Schema(
      name = "PersonTold",
      requiredProperties = {"telling", "reader"})
  public record PersonToldAnswer(
      PatientMessages.PersonTelling telling, PatientMessages.Reader reader) {

    static PersonToldAnswer of(PatientMessages.Told told) {
      return told == null ? null : new PersonToldAnswer(told.telling(), told.reader());
    }
  }

  /**
   * What somebody must know before recording that the Record arrived another way.
   *
   * @param telling what the Old Practice will hear, as for an end. It goes back with the button
   * @param earlier what became of telling it before, when it hears nothing now. Left out otherwise,
   *     and when it never got the Request
   * @param heldUntil the day on which the last files are deleted that the practice has and nobody
   *     has confirmed. Until then, nothing can be recorded. Left out when there are none
   */
  @Schema(name = "RequestArriving", requiredProperties = "telling")
  public record ArrivingAnswer(Telling telling, Told earlier, LocalDate heldUntil) {

    static ArrivingAnswer of(OpenedRequest.Arriving arriving) {
      return arriving == null
          ? null
          : new ArrivingAnswer(arriving.telling(), arriving.earlier(), arriving.heldUntil());
    }
  }

  /**
   * How the Record arrived another way.
   *
   * @param route left out when this version doesn't know it
   * @param by the name of whoever recorded it, also when they have left since. Left out without one
   * @param toldOfEnd whether what the Old Practice was told is about an end before it, and not
   *     about this
   */
  @Schema(
      name = "OtherArrival",
      requiredProperties = {"at", "toldOfEnd"})
  public record OtherArrivalAnswer(Route route, Instant at, String by, boolean toldOfEnd) {

    static OtherArrivalAnswer of(OpenedRequest.OtherArrival arrival) {
      return arrival == null
          ? null
          : new OtherArrivalAnswer(
              arrival.route(), arrival.at(), arrival.by(), arrival.isToldOfEnd());
    }
  }

  /**
   * Whether a closed Request can be opened again. The days are by the calendar of the practice.
   *
   * @param to the step that it goes back to. Left out when it can't be opened
   * @param day on which its signature is or was too old, or else on which it is deleted. Left out
   *     when there is none, or none yet
   * @param othersWait whether it can't be opened any more once the form is signed for the others
   * @param why it can't be opened
   * @param other the open one of the same signature that goes to the same Old Practice, when that
   *     is why
   * @param otherReference of that one
   */
  @Schema(
      name = "Reopening",
      requiredProperties = {"othersWait"})
  public record ReopeningAnswer(
      Status to,
      LocalDate day,
      boolean othersWait,
      NotReopened why,
      UUID other,
      String otherReference) {

    static ReopeningAnswer of(OpenedRequest.Reopen one) {
      return one == null
          ? null
          : new ReopeningAnswer(
              one.to(), one.day(), one.othersWait(), one.why(), one.other(), one.otherReference());
    }
  }

  /** Another Request of the same signature that was sent. Its link goes on. */
  @Schema(
      name = "SentOther",
      requiredProperties = {"id", "reference", "status", "oldPractice"})
  public record SentOtherAnswer(UUID id, String reference, Status status, String oldPractice) {}

  /** Another Request for the same Patient to the same Old Practice, of another signature. */
  @Schema(
      name = "OtherRequest",
      requiredProperties = {"id", "reference", "preparedAt"})
  public record OtherRequestAnswer(UUID id, String reference, Instant preparedAt) {

    private static List<OtherRequestAnswer> of(List<ExistingRequest> others) {
      return others.stream()
          .map(one -> new OtherRequestAnswer(one.id(), one.reference(), one.preparedAt()))
          .toList();
    }
  }

  /**
   * Somebody pressed "Send", and it hasn't left.
   *
   * @param by the name of whoever pressed. Left out without one
   * @param address that it will go to
   * @param millisecondsLeft until it leaves, by the clock of the server. It can take a little
   *     longer
   */
  @Schema(
      name = "PendingSending",
      requiredProperties = {"address", "millisecondsLeft"})
  public record PendingAnswer(String by, String address, long millisecondsLeft) {}

  /**
   * What sending it needs, as long as it is ready to be sent, or can go again: after a refusal, or
   * when what was sent isn't to the address of the Old Practice any more.
   *
   * @param version to send back with "Send" and "Undo"
   * @param address the confirmed one, which goes back with "Send". Left out when there is none that
   *     can be used
   * @param confirmedOn the day on which somebody confirmed it on the phone. Never who, or in which
   *     practice. Left out when it isn't known
   * @param missing why it can't be sent now. Empty when it can
   * @param urgent what was chosen the last time. Always false for one that was sent before, until
   *     somebody presses "Send" again
   * @param notSent why it wasn't sent after somebody had pressed "Send". Left out without a reason
   * @param others open ones, the newest first
   * @param deletesUnsentFiles whether sending it again deletes files that the Old Practice may have
   *     added and not sent. It doesn't say whether there are any
   */
  @Schema(
      name = "RequestSending",
      requiredProperties = {"version", "missing", "urgent", "others", "deletesUnsentFiles"})
  public record SendingAnswer(
      int version,
      String address,
      LocalDate confirmedOn,
      List<NotSent> missing,
      boolean urgent,
      PendingAnswer pending,
      NotSent notSent,
      List<OtherRequestAnswer> others,
      boolean deletesUnsentFiles) {

    static SendingAnswer of(OpenedRequest.Sending sending) {
      if (sending == null) {
        return null;
      }
      var pending = sending.pending();
      return new SendingAnswer(
          sending.version(),
          sending.address(),
          sending.confirmedOn(),
          sending.missing(),
          sending.isUrgent(),
          pending == null
              ? null
              : new PendingAnswer(pending.by(), pending.address(), pending.left().toMillis()),
          sending.notSent(),
          OtherRequestAnswer.of(sending.others()),
          sending.isUploadOn());
    }
  }

  /**
   * @param address that it went to
   * @param emailState what is known of the email that brought it, or of the reminder of the next
   *     one
   * @param remindedOn the day at the Old Practice of the newest reminder that has left, when the
   *     email that brought the Request never arrived. Otherwise left out
   * @param lockedAt when its link was locked after too many wrong codes, to send back when somebody
   *     unlocks it. Left out unless it is locked
   * @param addressNews what became of the address. Never who wanted that, or whose email came back.
   *     Left out when it is still right
   * @param reminders left out when none can come in this status
   * @param earlier every other time that it was sent, the newest first
   */
  @Schema(
      name = "SentRequest",
      requiredProperties = {"address", "urgent", "emailState", "earlier"})
  public record SentAnswer(
      String address,
      boolean urgent,
      EmailState emailState,
      LocalDate remindedOn,
      Instant lockedAt,
      AddressNews addressNews,
      RemindersAnswer reminders,
      List<EarlierSendingAnswer> earlier) {

    static SentAnswer of(OpenedRequest.Sent sent) {
      return sent == null
          ? null
          : new SentAnswer(
              sent.address(),
              sent.isUrgent(),
              sent.email(),
              sent.remindedOn(),
              sent.lockedAt(),
              sent.news(),
              RemindersAnswer.of(sent.reminders()),
              sent.earlier().stream()
                  .map(one -> new EarlierSendingAnswer(one.address(), one.at(), one.email()))
                  .toList());
    }
  }

  /**
   * How it stands with the reminders since it was sent the last time.
   *
   * @param sent so many have left, without those that the Old Practice asked for
   * @param most so many the practice wants
   * @param lastAt when the last one was made, of either kind. It leaves on the same day. Left out
   *     without one
   * @param nextOn the day at the Old Practice on which the next one is due, or on which they count
   *     as run out after the last one. It can be later. Left out when it isn't known
   * @param why no other one comes, or none now. Left out when the next one comes on that day
   * @param pausedUntil the day at the Old Practice on which they go on. Left out when they aren't
   *     paused
   * @param pauseReason in the words of Staff, for the people of the practice only. Left out without
   *     one
   * @param askedOn the day that the Old Practice chose for one. Left out without one, and once that
   *     is done
   * @param firstDay for a pause, at the Old Practice. Left out when none is possible, as the next
   *     one
   * @param lastDay the link can need to be extended for it
   * @param linkWorks whether the link of the Old Practice can be used now
   * @param goOn whether reminders of the practice follow after a pause, perhaps with a longer link.
   *     Left out when none can come in this status
   */
  @Schema(
      name = "RequestReminders",
      requiredProperties = {"sent", "most", "linkWorks"})
  public record RemindersAnswer(
      int sent,
      int most,
      Instant lastAt,
      LocalDate nextOn,
      NoReminder why,
      LocalDate pausedUntil,
      String pauseReason,
      LocalDate askedOn,
      LocalDate firstDay,
      LocalDate lastDay,
      boolean linkWorks,
      Boolean goOn) {

    static RemindersAnswer of(OpenedRequest.Reminders one) {
      return one == null
          ? null
          : new RemindersAnswer(
              one.sent(),
              one.most(),
              one.lastAt(),
              one.nextOn(),
              one.why(),
              one.pausedUntil(),
              one.pauseReason(),
              one.askedOn(),
              one.firstDay(),
              one.lastDay(),
              one.linkWorks(),
              one.goOn());
    }

    /** Never the reason, because this can get into a log. */
    @Override
    public String toString() {
      return "RemindersAnswer " + sent + " " + most + " " + why;
    }
  }

  /**
   * @param emailState what is known of its email now. Left out when it hadn't left before the
   *     Request was sent again
   */
  @Schema(
      name = "EarlierSending",
      requiredProperties = {"address", "at"})
  public record EarlierSendingAnswer(String address, Instant at, EmailState emailState) {}

  /**
   * What the Old Practice sent is being checked.
   *
   * @param questions about how many files it must say something first. It is asked itself
   * @param told whether the email that asks it has left. Left out while none is due
   */
  @Schema(
      name = "CheckedFiles",
      requiredProperties = {"sentAt", "questions"})
  public record CheckedAnswer(Instant sentAt, int questions, Told told) {

    static CheckedAnswer of(OpenedRequest.Checked checked) {
      return checked == null
          ? null
          : new CheckedAnswer(checked.sentAt(), checked.questions(), checked.told());
    }
  }

  /**
   * @param why left out when this version doesn't know it
   */
  @Schema(name = "RefusedCount", requiredProperties = "count")
  public record RefusedCountAnswer(RefusedWhy why, int count) {

    private static List<RefusedCountAnswer> of(Map<RefusedWhy, Integer> reasons) {
      return reasons.entrySet().stream()
          .map(one -> new RefusedCountAnswer(one.getKey(), one.getValue()))
          .toList();
    }
  }

  /**
   * The practice has what the Old Practice sent. The files themselves are in the rounds.
   *
   * @param leftOut how many the Old Practice left out, for each reason. Empty when nothing is
   *     missing. Never the name of a file
   */
  @Schema(
      name = "ReceivedFiles",
      requiredProperties = {"at", "files", "leftOut"})
  public record ReceivedAnswer(Instant at, int files, List<RefusedCountAnswer> leftOut) {

    static ReceivedAnswer of(OpenedRequest.Received received) {
      return received == null
          ? null
          : new ReceivedAnswer(
              received.at(), received.files(), RefusedCountAnswer.of(received.leftOut()));
    }
  }

  /**
   * What came at one time, as far as the practice still has it.
   *
   * @param id to say which was the newest one when somebody confirms them
   * @param senderName as somebody of the Old Practice typed it
   * @param round which sending it was, as the History says it, too
   * @param kind left out when this version doesn't know it
   * @param forMore whether it came after somebody asked for more files. Then the kind is about what
   *     was asked for, and not about the whole record
   * @param leftOut how many the Old Practice left out of it, for each reason. Never the name of a
   *     file
   * @param deletedOn the day on which its files are deleted that nobody confirmed until then, by
   *     the calendar of the practice. It is later after a suspension
   */
  @Schema(
      name = "ReceivedRound",
      requiredProperties = {
        "id",
        "round",
        "receivedAt",
        "senderName",
        "forMore",
        "leftOut",
        "deletedOn",
        "files"
      })
  public record RoundAnswer(
      UUID id,
      int round,
      Instant receivedAt,
      String senderName,
      DeliveryKind kind,
      boolean forMore,
      List<RefusedCountAnswer> leftOut,
      LocalDate deletedOn,
      List<ReceivedFileAnswer> files) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "RoundAnswer " + receivedAt;
    }

    static RoundAnswer of(RecordDownloads.Round round) {
      return new RoundAnswer(
          round.id(),
          round.round(),
          round.at(),
          round.senderName(),
          round.kind(),
          round.isForMore(),
          RefusedCountAnswer.of(round.leftOut()),
          round.deletedOn(),
          round.files().stream().map(ReceivedFileAnswer::of).toList());
    }
  }

  /**
   * One file.
   *
   * @param name as its sender wrote it. It can name the Patient
   * @param number its place among those that came together. It stays when another one is deleted
   * @param savedAs what it is called on the computer of whoever downloads it
   * @param compared only a hint: whether the name and the date of birth of the Patient were found
   *     in it. It names nobody else. Left out when this version doesn't know it
   * @param blocked whether a virus was found in it after it was received. Then nobody can download
   *     it
   * @param firstDownloadedAt when somebody of the practice got it for the first time. Left out when
   *     nobody did
   */
  @Schema(
      name = "ReceivedFile",
      requiredProperties = {"id", "name", "size", "number", "savedAs", "blocked"})
  public record ReceivedFileAnswer(
      UUID id,
      String name,
      long size,
      int number,
      String savedAs,
      Compared compared,
      boolean blocked,
      Instant firstDownloadedAt) {

    /** Never the name, because this can get into a log. */
    @Override
    public String toString() {
      return "ReceivedFileAnswer " + id;
    }

    static ReceivedFileAnswer of(RecordDownloads.Shown file) {
      return new ReceivedFileAnswer(
          file.id(),
          file.name(),
          file.size(),
          file.number(),
          file.savedAs(),
          file.compared(),
          file.isBlocked(),
          file.firstDownloadedAt());
    }
  }

  /**
   * Somebody confirmed that all files belong to the right Patient, and every copy is deleted.
   *
   * @param by the name of that person, also when they have left since. Left out without one
   */
  @Schema(name = "ConfirmedFiles", requiredProperties = "at")
  public record ConfirmedAnswer(Instant at, String by) {

    static ConfirmedAnswer of(OpenedRequest.Confirmed confirmed) {
      return confirmed == null ? null : new ConfirmedAnswer(confirmed.at(), confirmed.by());
    }
  }

  /**
   * What came at one time and was deleted, because nobody had confirmed it when its time was over.
   *
   * @param round which sending it was
   * @param blocked how many of the files nobody could download any more, because a virus was found
   *     in them
   */
  @Schema(
      name = "EndedRound",
      requiredProperties = {"at", "round", "files", "blocked"})
  public record EndedAnswer(Instant at, int round, int files, int blocked) {

    static EndedAnswer of(History.EndedFiles ended) {
      return new EndedAnswer(ended.at(), ended.round(), ended.files(), ended.blocked());
    }
  }

  /**
   * What the page must show before somebody asks for more files, and must send back.
   *
   * @param newest the newest of the times that files came, by its ID. Left out when none ever did
   * @param address the confirmed one of the Old Practice. Left out without one that can be used
   * @param confirmedOn when somebody called for it, as above. Left out when it isn't known
   * @param missing why nobody can ask now. Empty when they can
   * @param others open ones to the same Old Practice, the newest first
   * @param lastTime whether nobody can open the Request again when it is closed because nothing
   *     came. Its signature is too old by then
   */
  @Schema(
      name = "AskingForMoreFiles",
      requiredProperties = {"missing", "others", "lastTime"})
  public record AskingForMoreAnswer(
      UUID newest,
      String address,
      LocalDate confirmedOn,
      List<NotSent> missing,
      List<OtherRequestAnswer> others,
      boolean lastTime) {

    static AskingForMoreAnswer of(OpenedRequest.AskingForMore asking) {
      return asking == null
          ? null
          : new AskingForMoreAnswer(
              asking.newest(),
              asking.address(),
              asking.confirmedOn(),
              asking.missing(),
              OtherRequestAnswer.of(asking.others()),
              asking.isLastTime());
    }
  }

  /**
   * Somebody asked for more files.
   *
   * @param press that the page made before it asked, so that it finds its own after a lost answer
   * @param by the name of that person, also when they have left since. Left out without one
   * @param message what was missing, in their words
   * @param open whether nothing has come for it yet
   */
  @Schema(
      name = "AskedForFiles",
      requiredProperties = {"id", "press", "at", "message", "open"})
  public record AskedFilesAnswer(
      UUID id, UUID press, String by, Instant at, String message, boolean open) {

    static AskedFilesAnswer of(OpenedRequest.AskedFiles asked) {
      return new AskedFilesAnswer(
          asked.id(), asked.press(), asked.by(), asked.at(), asked.message(), asked.isOpen());
    }

    /** Never the message, because this can get into a log. */
    @Override
    public String toString() {
      return "Asked " + id;
    }
  }

  /**
   * None of the files that the Old Practice sent was accepted, so it must send others.
   *
   * @param reasons never the name of a file
   * @param told whether the email about it has left
   */
  @Schema(
      name = "NotAcceptedFiles",
      requiredProperties = {"reasons", "told"})
  public record NotAcceptedAnswer(List<RefusedCountAnswer> reasons, Told told) {

    static NotAcceptedAnswer of(OpenedRequest.NotAccepted files) {
      return files == null
          ? null
          : new NotAcceptedAnswer(RefusedCountAnswer.of(files.reasons()), files.told());
    }
  }

  /**
   * What the Old Practice sent was deleted before the practice got it, so it must send files again.
   *
   * @param why NO_ANSWER or NOT_CHECKED
   * @param told whether the email about it has left
   */
  @Schema(
      name = "DeletedFiles",
      requiredProperties = {"why", "told"})
  public record DeletedAnswer(ReturnedWhy why, Told told) {

    static DeletedAnswer of(OpenedRequest.Deleted files) {
      return files == null ? null : new DeletedAnswer(files.why(), files.told());
    }
  }

  /**
   * What the Old Practice answered instead of sending the Record.
   *
   * @param kind left out when this version doesn't know it
   * @param reason in its own words, for the people of the practice only. Left out without one
   */
  @Schema(
      name = "GivenAnswer",
      requiredProperties = {"id", "at"})
  public record GivenAnswerAnswer(UUID id, AnswerKind kind, String reason, Instant at) {

    static GivenAnswerAnswer of(GivenAnswer given) {
      return new GivenAnswerAnswer(given.id(), given.kind(), given.reason(), given.at());
    }

    /** Never the reason. */
    @Override
    public String toString() {
      return "GivenAnswerAnswer " + id;
    }
  }

  /**
   * What to know before letting the Old Practice go on with the link that it has.
   *
   * @param until when that link is or was over. Left out when it has none
   * @param link what that link is good for. With one that has ended, nobody can resume
   */
  @Schema(name = "RequestResume", requiredProperties = "link")
  public record ResumeAnswer(Instant until, LinkState link) {

    static ResumeAnswer of(OpenedRequest.Resume resume) {
      return resume == null ? null : new ResumeAnswer(resume.until(), resume.link());
    }
  }

  /**
   * How long the link of the Old Practice works, and what more time it can get.
   *
   * @param until when its time is or was over. While it is on hold, that moves on
   * @param untilDay the same by the calendar of the practice
   * @param moves to send back with "extend", so that an older page changes nothing
   * @param extendedTo the day until which it works when somebody extends it now, to send back too.
   *     Left out when nobody can
   * @param last whether nobody can extend it once more after that
   * @param onHold whether nobody can use it at the moment
   * @param why nobody can extend it. Left out when somebody can
   */
  @Schema(
      name = "RequestLinkTime",
      requiredProperties = {"until", "untilDay", "moves", "last", "onHold"})
  public record LinkTimeAnswer(
      Instant until,
      LocalDate untilDay,
      int moves,
      LocalDate extendedTo,
      boolean last,
      boolean onHold,
      NoExtension why) {

    static LinkTimeAnswer of(OpenedRequest.LinkTime time) {
      return time == null
          ? null
          : new LinkTimeAnswer(
              time.until(),
              time.untilDay(),
              time.moves(),
              time.extendedTo(),
              time.isLast(),
              time.isOnHold(),
              time.why());
    }
  }

  /**
   * A file is missing in what the practice has, and the Old Practice can add it, or has sent it.
   *
   * @param until the last whole day for it, at the practice. Left out once nothing can be added any
   *     more
   * @param untilAt the moment itself, only when no whole day is left
   * @param stopped why nobody can add anything until somebody ends that. Left out when it is
   *     possible
   * @param sentAt when the files were sent that are being checked now. Left out without them
   * @param files how many those are
   * @param missing how many were left out the last time that something arrived
   * @param lost whether files were sent that the practice never gets, because their link ended
   */
  @Schema(
      name = "AddingFiles",
      requiredProperties = {"files", "missing", "lost"})
  public record AddingAnswer(
      LocalDate until,
      Instant untilAt,
      AddingStopped stopped,
      Instant sentAt,
      int files,
      int missing,
      boolean lost) {

    /** Who can end it: whoever unlocks the link, or whoever decides about the Old Practice. */
    @Schema(name = "AddingStopped")
    public enum AddingStopped {
      LOCKED,
      ON_HOLD
    }

    static AddingAnswer of(OpenedRequest.Adding adding) {
      return adding == null
          ? null
          : new AddingAnswer(
              adding.until() == null ? null : adding.until().day(),
              adding.until() == null ? null : adding.until().at(),
              adding.stopped() == null ? null : AddingStopped.valueOf(adding.stopped().name()),
              adding.sentAt(),
              adding.files(),
              adding.missing(),
              adding.isLost());
    }
  }

  /**
   * Everything about one Request.
   *
   * @param pack what one signature is for, which can hold more Requests
   * @param packVersion to send with a check of the Patient, because that is about what is shown
   *     here
   * @param status left out when this version doesn't know it
   * @param closedChoice what Staff chose as the reason when they closed it. Left out without one
   * @param closedNote their own words, only for "OTHER"
   * @param reopening left out unless it is closed
   * @param stop left out when it can't be withdrawn or closed
   * @param arrival what the patient, or whoever signed, hears when somebody confirms the received
   *     files, or records that the Record arrived another way. Left out when nobody can now
   * @param told what the Old Practice learned about the end. Left out unless Staff withdrew or
   *     closed it after it was sent, or its Record arrived another way
   * @param filesDeleted whether it ended like this while files that had arrived weren't released to
   *     the practice yet, so that they are deleted
   * @param arriving left out when nobody can record that its Record arrived another way
   * @param otherArrival left out unless that completed it
   * @param sentOthers of the same signature, which this Request doesn't end
   * @param sending left out when it can't be sent now
   * @param sent left out when it was never sent
   * @param checked left out unless files are being checked
   * @param received left out unless the practice has files that nobody has done anything with
   * @param adding left out unless the Old Practice can add a missing file to those, or one that it
   *     added is being checked
   * @param rounds the files that the practice has, the newest time first. Empty when there are none
   * @param confirmed who confirmed them, when that completed the Request
   * @param ended what was deleted because nobody confirmed it in time, the last first. Empty once
   *     the Request is Complete
   * @param moreFiles left out when nobody can ask for more files in this status
   * @param askedFiles each time that somebody asked for more, the newest first
   * @param notAccepted left out unless none of the files was accepted that were sent last
   * @param deleted left out unless those that were sent last were deleted for another reason
   * @param takenBack why the Old Practice took back what it had sent last, while it can send again.
   *     Left out for the reasons above
   * @param refusedToo only beside NOT_THEIRS: how many of those weren't accepted before, for each
   *     reason
   * @param perhapsWrong how many files weren't accepted because they seemed to be for somebody else
   *     or about several people, for each of the two. With the first one, the name or the date of
   *     birth in this Request may be wrong
   * @param answers what the Old Practice answered, the newest first
   * @param resume left out unless Staff can let the Old Practice go on
   * @param linkTime left out unless it waits for the Old Practice, and while it is about to be sent
   * @param namedAs how the Signed Form names the Old Practice, when FilesAcross found that it is
   *     the same one under another name. Left out otherwise
   * @param staying the Old Practice that this Request is moving to, because FilesAcross found that
   *     both are the same. Left out otherwise, and once it has ended, because then it can stay
   *     where it is
   * @param twice how far another Request of the same signature is that is for the same Old Practice
   *     under another name, so that Staff must close this one, or one of both. Left out otherwise
   * @param patient the name
   * @param days since it got its status, by the calendar of the practice
   * @param patientCheck the last check of the Patient, also when it ended. Left out without one
   * @param canCheckPatient whether it can be recorded, changed or withdrawn now
   * @param notBelieved whether a Request of the same signature was closed because somebody of the
   *     practice doesn't believe that this person is the Patient
   * @param missing what must be done before anything of the pack can be sent, apart from the
   *     signature
   * @param frozen whether a form of the pack is signed, so that nobody can change what it says
   * @param othersWait whether another Request of the pack waits for a signature
   * @param signedForm left out when nobody signed it here, and for one on paper
   * @param paperForm left out unless it was signed on paper
   * @param lastEmail where the form was emailed to last. Left out when it never was, and when
   *     nothing waits for a signature
   * @param history the newest first
   * @param moreHistory whether there are entries before these
   * @param notes of the people of the practice, the newest first
   * @param moreNotes whether there are some before these
   * @param waiting what it needs from whoever asks
   */
  @Schema(
      name = "OpenedRequest",
      requiredProperties = {
        "id",
        "pack",
        "packVersion",
        "reference",
        "since",
        "days",
        "oldPractice",
        "patient",
        "dateOfBirth",
        "someoneElseSigns",
        "canCheckPatient",
        "notBelieved",
        "missing",
        "frozen",
        "othersWait",
        "filesDeleted",
        "refusedToo",
        "perhapsWrong",
        "sentOthers",
        "rounds",
        "ended",
        "askedFiles",
        "answers",
        "history",
        "moreHistory",
        "notes",
        "moreNotes",
        "waiting"
      })
  public record OpenedRequestAnswer(
      UUID id,
      UUID pack,
      int packVersion,
      String reference,
      Status status,
      ClosedReason closedReason,
      CloseChoice closedChoice,
      String closedNote,
      ReopeningAnswer reopening,
      StopAnswer stop,
      PersonToldAnswer arrival,
      Told told,
      boolean filesDeleted,
      ArrivingAnswer arriving,
      OtherArrivalAnswer otherArrival,
      List<SentOtherAnswer> sentOthers,
      SendingAnswer sending,
      SentAnswer sent,
      CheckedAnswer checked,
      ReceivedAnswer received,
      AddingAnswer adding,
      List<RoundAnswer> rounds,
      ConfirmedAnswer confirmed,
      List<EndedAnswer> ended,
      AskingForMoreAnswer moreFiles,
      List<AskedFilesAnswer> askedFiles,
      NotAcceptedAnswer notAccepted,
      DeletedAnswer deleted,
      ReturnedWhy takenBack,
      List<RefusedCountAnswer> refusedToo,
      List<RefusedCountAnswer> perhapsWrong,
      List<GivenAnswerAnswer> answers,
      ResumeAnswer resume,
      LinkTimeAnswer linkTime,
      Instant since,
      long days,
      AskedOldPracticeAnswer oldPractice,
      ListedOldPracticeAnswer namedAs,
      OldPracticeAnswer staying,
      SigningPack.Twice twice,
      String patient,
      LocalDate dateOfBirth,
      String previousName,
      String email,
      String phone,
      boolean someoneElseSigns,
      LocalDate appointment,
      PatientCheckAnswer patientCheck,
      boolean canCheckPatient,
      boolean notBelieved,
      Set<MissingForSending> missing,
      boolean frozen,
      boolean othersWait,
      SignedFormAnswer signedForm,
      PaperFormAnswer paperForm,
      LastEmailAnswer lastEmail,
      List<HistoryEntryAnswer> history,
      boolean moreHistory,
      List<NoteAnswer> notes,
      boolean moreNotes,
      WaitingAnswer waiting) {

    static OpenedRequestAnswer of(OpenedRequest opened) {
      var request = opened.request();
      var patient = opened.pack().patient();
      var closing = opened.closing();
      return new OpenedRequestAnswer(
          request.id(),
          opened.pack().id(),
          opened.pack().version(),
          request.reference(),
          request.status(),
          request.reason(),
          closing == null ? null : closing.choice(),
          closing == null ? null : closing.note(),
          ReopeningAnswer.of(opened.reopening()),
          StopAnswer.of(opened.stop()),
          PersonToldAnswer.of(opened.arrival()),
          opened.told(),
          opened.wasBeingChecked(),
          ArrivingAnswer.of(opened.arriving()),
          OtherArrivalAnswer.of(opened.otherArrival()),
          opened.sentOthers().stream()
              .map(one ->
                  new SentOtherAnswer(
                      one.id(), one.reference(), one.status(), one.oldPractice().name()))
              .toList(),
          SendingAnswer.of(opened.sending()),
          SentAnswer.of(opened.sent()),
          CheckedAnswer.of(opened.checked()),
          ReceivedAnswer.of(opened.received()),
          AddingAnswer.of(opened.adding()),
          opened.rounds().stream().map(RoundAnswer::of).toList(),
          ConfirmedAnswer.of(opened.confirmed()),
          opened.ended().stream().map(EndedAnswer::of).toList(),
          AskingForMoreAnswer.of(opened.askingForMore()),
          opened.askedFiles().stream().map(AskedFilesAnswer::of).toList(),
          NotAcceptedAnswer.of(opened.notAccepted()),
          DeletedAnswer.of(opened.deleted()),
          opened.takenBack(),
          RefusedCountAnswer.of(opened.refusedToo()),
          RefusedCountAnswer.of(opened.perhapsWrong()),
          opened.answers().stream().map(GivenAnswerAnswer::of).toList(),
          ResumeAnswer.of(opened.resume()),
          LinkTimeAnswer.of(opened.linkTime()),
          opened.since(),
          opened.days(),
          AskedOldPracticeAnswer.of(request.oldPractice()),
          request.namedAs() == null ? null : ListedOldPracticeAnswer.of(request.namedAs()),
          request.staying() == null || request.isFinished()
              ? null
              : OldPracticeAnswer.of(request.staying()),
          opened.pack().twice(request),
          patient.name(),
          patient.dateOfBirth(),
          patient.previousName(),
          patient.email(),
          patient.phone(),
          patient.someoneElseSigns(),
          opened.pack().appointment(),
          PatientCheckAnswer.of(opened.pack().patientCheck()),
          opened.pack().canCheckPatient(),
          opened.pack().isNotBelieved(),
          opened.pack().missing(request),
          opened.pack().isFrozen(),
          opened.pack().othersWait(request),
          request.paper() == null ? SignedFormAnswer.of(opened.pack()) : null,
          PaperFormAnswer.of(opened.pack(), request),
          LastEmailAnswer.of(opened.lastEmail()),
          opened.history().entries().stream().map(HistoryEntryAnswer::of).toList(),
          opened.history().hasMore(),
          opened.notes().notes().stream().map(NoteAnswer::of).toList(),
          opened.notes().hasMore(),
          WaitingAnswer.of(opened.waiting(), request.oldPractice().phone()));
    }
  }

  /**
   * What waits for whoever asks, with what they need to do it.
   *
   * @param needsAction as in the lists: whether any of it isn't put off
   * @param reasons all of them, also of calls that somebody put off. Empty when nothing waits
   * @param calls one for each side that somebody must phone, also when it is put off
   * @param firstDay that somebody can choose to put off a call, by the calendar of the practice
   * @param practiceName for what Staff say on the phone
   */
  @Schema(
      name = "WaitingWork",
      requiredProperties = {
        "needsAction",
        "reasons",
        "calls",
        "firstDay",
        "lastDay",
        "practiceName"
      })
  public record WaitingAnswer(
      boolean needsAction,
      List<NeedAnswer> reasons,
      List<CallAnswer> calls,
      LocalDate firstDay,
      LocalDate lastDay,
      String practiceName) {

    static WaitingAnswer of(OpenedRequest.Waiting waiting, String phone) {
      var calls = new ArrayList<CallAnswer>();
      for (var about : CallAbout.values()) {
        var version = waiting.versions().get(about);
        if (version != null) {
          var isToPatient = about == CallAbout.PATIENT;
          calls.add(
              new CallAnswer(
                  about,
                  version,
                  waiting.needs().until(about),
                  isToPatient ? waiting.callName() : null,
                  isToPatient && waiting.isSigner() ? true : null,
                  isToPatient && waiting.isStillToSign() ? true : null,
                  isToPatient ? waiting.phone() : phone,
                  waiting.needs().all().stream()
                      .filter(need -> isToPatient && need.call() != null)
                      .map(Need::call)
                      .toList()));
        }
      }
      return new WaitingAnswer(
          waiting.needs().isAction(),
          waiting.needs().all().stream().map(NeedAnswer::of).toList(),
          calls,
          waiting.firstDay(),
          waiting.lastDay(),
          waiting.practiceName());
    }
  }

  /**
   * @param version stands for the reasons to phone, and goes back with a day
   * @param putOffUntil left out unless somebody put it off and nothing new came since
   * @param name of the Patient, or of whoever signed. Left out for the Old Practice, and when
   *     nobody knows who signed
   * @param signer whether it is whoever signed for the Patient. Left out otherwise
   * @param stillToSign whether somebody else was going to sign and nobody has, so the call is for
   *     that person, whose name nobody knows. Left out otherwise
   * @param phone left out when none is known
   * @param ids of the calls to the Patient, which go back with "Done". Empty for the Old Practice
   */
  @Schema(
      name = "WaitingCall",
      requiredProperties = {"about", "version", "ids"})
  public record CallAnswer(
      CallAbout about,
      String version,
      LocalDate putOffUntil,
      String name,
      Boolean signer,
      Boolean stillToSign,
      String phone,
      List<UUID> ids) {

    /** Never the name or the number, because this can get into a log. */
    @Override
    public String toString() {
      return "CallAnswer " + about;
    }
  }

  /**
   * @param form as the progress of the form names it
   * @param isOffered whether the next one can go to the same address: nothing went wrong with it,
   *     and whoever signs and the patient's own address are as they were
   */
  @Schema(
      name = "LastFormEmail",
      requiredProperties = {"form", "address", "isOffered"})
  public record LastEmailAnswer(UUID form, String address, boolean isOffered) {

    private static LastEmailAnswer of(OpenedRequest.LastEmail one) {
      return one == null ? null : new LastEmailAnswer(one.form(), one.address(), one.isOffered());
    }
  }

  /** An older part of the History, without anything about the Patient. */
  @Schema(
      name = "EarlierHistory",
      requiredProperties = {"history", "moreHistory"})
  public record HistoryAnswer(List<HistoryEntryAnswer> history, boolean moreHistory) {

    static HistoryAnswer of(HistoryPart part) {
      return new HistoryAnswer(
          part.entries().stream().map(HistoryEntryAnswer::of).toList(), part.hasMore());
    }
  }

  /**
   * @param name of a person of the practice, also of one who left. Left out without one
   */
  @Schema(
      name = "RequestOpening",
      requiredProperties = {"id", "at"})
  public record OpeningAnswer(UUID id, String name, Instant at) {}

  /**
   * @param openings the last one first
   * @param more whether there are some before these
   */
  @Schema(
      name = "RequestOpenings",
      requiredProperties = {"openings", "more"})
  public record OpeningsAnswer(List<OpeningAnswer> openings, boolean more) {

    static OpeningsAnswer of(Openings found) {
      return new OpeningsAnswer(
          found.openings().stream()
              .map(one -> new OpeningAnswer(one.id(), one.name(), one.at()))
              .toList(),
          found.hasMore());
    }
  }

  private final Requests requests;
  private final CurrentCaller caller;

  RequestResource(Requests requests, CurrentCaller caller) {
    this.requests = requests;
    this.caller = caller;
  }

  /** Changes nothing. The place to go on from holds a date, so it stays out of the address. */
  @POST
  @Path("list")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description =
          "Open ones with the nearest coming appointment first, then the oldest. Finished ones with the last one first",
      content = @Content(schema = @Schema(implementation = RequestListAnswer.class)))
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
      description = "not-found, also for something of another practice, and for the Super Admin",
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
  public RequestListAnswer listRequests(
      @PathParam("practice") UUID practice, RequestListQuestion question) {
    onlyOwn(practice);
    var asked = ProblemException.unlessPresent(question);
    return RequestListAnswer.of(
        requests.list(
            caller.scope(),
            caller.signedIn(),
            ProblemException.unlessPresent(asked.list()),
            asked.after() == null ? null : asked.after().place()));
  }

  /**
   * Changes nothing. The words are the name of a Patient, so they travel in the body and never in
   * an address.
   */
  @POST
  @Path("search")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "Open and finished ones that fit, the best first",
      content = @Content(schema = @Schema(implementation = FoundRequestsAnswer.class)))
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
      description = "not-found, also for something of another practice, and for the Super Admin",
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
  public FoundRequestsAnswer searchRequests(
      @PathParam("practice") UUID practice, RequestSearchQuestion question) {
    onlyOwn(practice);
    return FoundRequestsAnswer.of(
        requests.search(
            caller.scope(),
            caller.signedIn(),
            ProblemException.unlessPresent(question).question()));
  }

  /**
   * For the Map: the same Requests as in the list of open ones, all at once and shorter. One person
   * can ask only two such questions at the same moment.
   */
  @GET
  @Path("open")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "Every open Request of the practice, or none when there are too many",
      content = @Content(schema = @Schema(implementation = OpenRequestsAnswer.class)))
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
      description = "not-found, also for something of another practice, and for the Super Admin",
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
  public OpenRequestsAnswer openRequests(@PathParam("practice") UUID practice) {
    onlyOwn(practice);
    return OpenRequestsAnswer.of(requests.allOpen(caller.scope(), caller.signedIn()));
  }

  /**
   * Whether anything changed. As every other question, it leaves the end of the session as it is.
   */
  @GET
  @Path("open/mark")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "What stands for all open Requests now",
      content = @Content(schema = @Schema(implementation = OpenMarkAnswer.class)))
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
      description = "not-found, also for something of another practice, and for the Super Admin",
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
  public OpenMarkAnswer openRequestsMark(@PathParam("practice") UUID practice) {
    onlyOwn(practice);
    return OpenMarkAnswer.of(requests.allOpen(caller.scope(), caller.signedIn()).mark());
  }

  /** Records who opened it, so it is no GET. */
  @POST
  @Path("{request}/open")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "Everything about it. The opening is recorded, once for each page",
      content = @Content(schema = @Schema(implementation = OpenedRequestAnswer.class)))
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
      description = "not-found, also for something of another practice, and for the Super Admin",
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
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response openRequest(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      OpenRequest question) {
    onlyOwn(practice);
    var asked = ProblemException.unlessPresent(question);
    onlyBy(asked.openedBy());
    return answer(
        requests.open(caller.scope(), caller.signedIn(), request, asked.pageId()),
        OpenedRequestAnswer::of);
  }

  /** For the page that is open. It is recorded too, when the page wasn't. */
  @POST
  @Path("{request}/history")
  @Consumes(MediaType.APPLICATION_JSON)
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_REQUEST, signIn = SignIn.PERSON_OF_PRACTICE)
  @APIResponse(
      responseCode = "200",
      description = "The entries before one that the page has",
      content = @Content(schema = @Schema(implementation = HistoryAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request, also for an entry that isn't in this History",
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
      description = "not-found, also for something of another practice, and for the Super Admin",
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
      description = "database-unavailable, or temporarily-unavailable when it takes too long",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public Response earlierHistory(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      EarlierHistoryRequest question) {
    onlyOwn(practice);
    var asked = ProblemException.unlessPresent(question);
    onlyBy(asked.openedBy());
    return answer(
        requests.openHistory(
            caller.scope(),
            caller.signedIn(),
            request,
            OpenRequest.idOf(asked.page()),
            ProblemException.unlessPresent(asked.before())),
        HistoryAnswer::of);
  }

  /**
   * "Viewed by". Nothing else says that it exists, so Staff learn of it from no answer.
   *
   * @param before the last opening that is there, to get the ones before it
   */
  @GET
  @Path("{request}/viewed-by")
  @Produces(MediaType.APPLICATION_JSON)
  @Access(action = Action.SEE_WHO_OPENED_REQUEST, signIn = SignIn.PRACTICE_ADMIN)
  @APIResponse(
      responseCode = "200",
      description = "Who opened it and when, the last one first",
      content = @Content(schema = @Schema(implementation = OpeningsAnswer.class)))
  @APIResponse(
      responseCode = "400",
      description = "bad-request, for an opening that isn't in this list",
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
      description = "not-found, also for something of another practice, and for the Super Admin",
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
  public Response requestViewedBy(
      @PathParam("practice") UUID practice,
      @PathParam("request") UUID request,
      @QueryParam("before") UUID before) {
    onlyOwn(practice);
    return answer(
        requests.openings(caller.scope(), caller.signedIn(), request, before), OpeningsAnswer::of);
  }

  /** The same for everything that shows a Patient. */
  static <T> Response answer(OpenResult<T> result, Function<T, ?> body) {
    return switch (result) {
      case OpenResult.Opened<T>(var shown) -> Response.ok(body.apply(shown)).build();
      case OpenResult.NotFound<T>() -> throw new ProblemException(ProblemCode.NOT_FOUND);
      case OpenResult.NoSuchPlace<T>() -> throw new ProblemException(ProblemCode.BAD_REQUEST);
      case OpenResult.Limit<T>(var nextAt) -> SigningPackResource.openingLimit(nextAt);
    };
  }

  private void onlyBy(String openedBy) {
    if (!caller.session().email().equals(ProblemException.unlessPresent(openedBy))) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }

  private void onlyOwn(UUID practice) {
    if (!caller.belongsTo(practice)) {
      throw new ProblemException(ProblemCode.NOT_FOUND);
    }
  }
}
