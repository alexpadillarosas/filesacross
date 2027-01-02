package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.core.email.EmailState;
import com.filesacross.core.files.RefusedWhy;
import com.filesacross.transfers.requests.Needs.PutOff;
import com.filesacross.transfers.requests.TaskReasons.Call;
import com.filesacross.transfers.requests.TaskReasons.Facts;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/** What a Request needs, from every fact that decides it. Real actions are in NeedsYouTest. */
class TaskReasonsTest {

  private static final Instant SINCE = Instant.parse("2027-01-04T00:00:00Z");
  private static final Instant LATER = SINCE.plus(Duration.ofDays(1));
  private static final LocalDate TODAY = LocalDate.parse("2027-01-07");
  private static final UUID MARK = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
  private static final Set<TaskReason> ALL = EnumSet.allOf(TaskReason.class);

  /** The facts of one Request. Nothing is special until a test says so. */
  private static final class Given {
    private Status status;
    private Instant since = SINCE;
    private boolean isAboutToLeave;
    private Instant lockedAt;
    private AddressNews news;
    private Instant heldSince;
    private EmailState email = EmailState.DELIVERED;
    private Instant ranOutAt;
    private boolean isPaused;
    private Instant waitedFrom;
    private LocalDate linkEndsOn;
    private boolean isLinkOver;
    private boolean waitsForOthers;
    private boolean isFormReturned;
    private FormNews form = FormNews.NONE;
    private Set<RefusedWhy> aboutAnother = Set.of();
    private boolean hasRecord;
    private List<Call> calls = List.of();

    private Given(Status status) {
      this.status = status;
    }

    private Facts facts() {
      return new Facts(
          status,
          since,
          isAboutToLeave,
          lockedAt,
          news,
          MARK,
          heldSince,
          email,
          ranOutAt,
          isPaused,
          waitedFrom,
          SINCE,
          linkEndsOn,
          isLinkOver,
          waitsForOthers,
          isFormReturned,
          form,
          aboutAnother,
          hasRecord,
          calls);
    }

    private List<TaskReason> reasons() {
      return TaskReasons.of(facts(), ALL).stream().map(Need::reason).toList();
    }
  }

  private static Given sent() {
    return new Given(Status.SENT);
  }

  @ParameterizedTest
  @EnumSource(Status.class)
  void theStatusAloneIsEnoughForThese(Status status) {
    assertThat(new Given(status).reasons())
        .isEqualTo(
            switch (status) {
              case REFUSED -> List.of(TaskReason.REFUSED);
              case CANNOT_UPLOAD -> List.of(TaskReason.CANNOT_UPLOAD);
              case READY_TO_SEND -> List.of(TaskReason.TO_SEND);
              default -> List.of();
            });
  }

  /** A release after this one can know another status. Nobody is told to do something wrong. */
  @Test
  void aStatusOfALaterReleaseNeedsNothing() {
    var given = new Given(null);
    given.lockedAt = SINCE;
    given.news = AddressNews.STOPPED;
    assertThat(given.reasons()).isEmpty();
  }

  @Test
  void whoeverLacksThePermissionSeesNoTask() {
    var given = new Given(Status.READY_TO_SEND);
    var allowed = EnumSet.complementOf(EnumSet.of(TaskReason.TO_SEND));
    assertThat(TaskReasons.of(given.facts(), allowed)).isEmpty();
  }

  /** About to leave: whoever sent it can still undo that, and then everything is as before. */
  @Test
  void whatIsAboutToLeaveNeedsOnlyItsPatientCall() {
    var given = new Given(Status.REFUSED);
    given.isAboutToLeave = true;
    given.calls = List.of(new Call(UUID.randomUUID(), PatientMessage.PROBLEM));
    assertThat(given.reasons()).containsExactly(TaskReason.TELL_PATIENT);
  }

  @Test
  void aClosedRequestCanStillNeedItsPatientCall() {
    var given = new Given(Status.CLOSED);
    var call = new Call(UUID.randomUUID(), PatientMessage.WITHDRAWN);
    given.calls = List.of(call);
    var need = TaskReasons.of(given.facts(), ALL).getFirst();
    assertThat(need.call()).isEqualTo(call.id());
    assertThat(need.message()).isEqualTo(PatientMessage.WITHDRAWN);
  }

  @ParameterizedTest
  @EnumSource(EmailState.class)
  void onlyAnEmailThatCannotArriveIsACall(EmailState state) {
    var given = sent();
    given.email = state;
    var isLost =
        EnumSet.of(
                EmailState.RETURNED,
                EmailState.NO_MAILBOX,
                EmailState.COMPLAINT,
                EmailState.NOT_TRIED,
                EmailState.FAILED)
            .contains(state);
    assertThat(given.reasons()).isEqualTo(isLost ? List.of(TaskReason.EMAIL_RETURNED) : List.of());
    // Once it was opened, it did arrive.
    given.status = Status.OPENED;
    assertThat(given.reasons()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(AddressNews.class)
  void theNewsOfTheAddressIsOneCall(AddressNews news) {
    var given = sent();
    given.news = news;
    given.heldSince = SINCE;
    given.email = EmailState.RETURNED;
    var expected =
        switch (news) {
          case PROPOSED -> List.of(TaskReason.CHANGE_PROPOSED, TaskReason.EMAIL_RETURNED);
          case REPLACED -> List.of(TaskReason.ADDRESS_REPLACED);
          case CONFIRMED_AGAIN -> List.of(TaskReason.CONFIRMED_AGAIN);
          case STOPPED -> List.of(TaskReason.EMAIL_RETURNED);
        };
    assertThat(given.reasons()).isEqualTo(expected);
  }

  @Test
  void whileFilesAreCheckedNobodyCanSendItAgain() {
    for (var news : List.of(AddressNews.REPLACED, AddressNews.CONFIRMED_AGAIN)) {
      var given = new Given(Status.BEING_CHECKED);
      given.news = news;
      assertThat(given.reasons()).isEmpty();
    }
  }

  @Test
  void itHasWaitedLongEnoughToTheMoment() {
    var given = sent();
    given.waitedFrom = SINCE;
    assertThat(given.reasons()).containsExactly(TaskReason.NOT_OPENED);
    given.isPaused = true;
    assertThat(given.reasons()).isEmpty();
    given.isPaused = false;
    given.isLinkOver = true;
    assertThat(given.reasons()).isEmpty();
    given.isLinkOver = false;
    given.status = Status.OPENED;
    assertThat(given.reasons()).isEmpty();
    given.status = Status.SENT;
    given.waitedFrom = SINCE.plusMillis(1);
    assertThat(given.reasons()).isEmpty();
  }

  @ParameterizedTest
  @EnumSource(Status.class)
  void remindersRanOutOnlyWhileAnAnswerIsMissing(Status status) {
    var given = new Given(status);
    given.ranOutAt = SINCE;
    var isOpen = status == Status.SENT || status == Status.OPENED;
    assertThat(given.reasons().contains(TaskReason.RAN_OUT)).isEqualTo(isOpen);
    given.isLinkOver = true;
    assertThat(given.reasons()).doesNotContain(TaskReason.RAN_OUT);
  }

  @Test
  void aLinkEndsUntilItIsOver() {
    var given = new Given(Status.OPENED);
    given.linkEndsOn = TODAY;
    assertThat(TaskReasons.of(given.facts(), ALL))
        .singleElement()
        .satisfies(need -> assertThat(need.day()).isEqualTo(TODAY));
    given.isLinkOver = true;
    assertThat(given.reasons()).isEmpty();
  }

  @Test
  void aFormHasItsReasonsOnlyUntilItIsSigned() {
    var given = new Given(Status.WAITING_FOR_SIGNATURE);
    given.isFormReturned = true;
    given.form = new FormNews(true, true, FormEmailProblem.RETURNED);
    assertThat(given.reasons())
        .containsExactly(
            TaskReason.FORM_RETURNED,
            TaskReason.FORM_ADDRESS,
            TaskReason.FORM_LOCKED,
            TaskReason.FORM_UNSIGNED);
    given.status = Status.OPENED;
    assertThat(given.reasons()).isEmpty();
  }

  @Test
  void nobodyIsToldToSendWhatOthersMustDecideFirst() {
    var given = new Given(Status.READY_TO_SEND);
    given.waitsForOthers = true;
    assertThat(given.reasons()).isEmpty();
  }

  @Test
  void aRecordIsOpenedOnceThereIsOne() {
    var given = new Given(Status.RECEIVED);
    assertThat(given.reasons()).isEmpty();
    given.hasRecord = true;
    assertThat(given.reasons()).containsExactly(TaskReason.RECORD_ARRIVED);
    given.status = Status.COMPLETE;
    assertThat(given.reasons()).isEmpty();
  }

  @Test
  void bothKindsOfFilesAboutSomebodyElseAreSaid() {
    var given = new Given(Status.OPENED);
    given.aboutAnother = EnumSet.allOf(RefusedWhy.class);
    assertThat(given.reasons())
        .containsExactly(TaskReason.FILE_OF_ANOTHER, TaskReason.FILE_OF_SEVERAL);
    given.aboutAnother =
        EnumSet.complementOf(EnumSet.of(RefusedWhy.OTHER_PERSON, RefusedWhy.SEVERAL_PEOPLE));
    assertThat(given.reasons()).isEmpty();
  }

  /** PUT_OFF: the day counts until it comes, and never for another call. */
  @Test
  void aCallComesBackOnItsDayOrWithAnotherOne() {
    var given = new Given(Status.REFUSED);
    var all = TaskReasons.of(given.facts(), ALL);
    var key = all.getFirst().key();
    var tomorrow = TODAY.plusDays(1);

    var putOff = Needs.of(all, new PutOff(tomorrow, Set.of(key)), null, TODAY);
    assertThat(putOff.isAction()).isFalse();
    assertThat(putOff.callAgainOn()).isEqualTo(tomorrow);
    assertThat(putOff.all()).isEqualTo(all);

    var onTheDay = Needs.of(all, new PutOff(tomorrow, Set.of(key)), null, tomorrow);
    assertThat(onTheDay.isAction()).isTrue();
    assertThat(onTheDay.callAgainOn()).isNull();

    // Locked too, and then also when it was refused again at another moment.
    given.lockedAt = LATER;
    var both = TaskReasons.of(given.facts(), ALL);
    assertThat(Needs.of(both, new PutOff(tomorrow, Set.of(key)), null, TODAY).shown())
        .isEqualTo(both);
    given.lockedAt = null;
    given.since = LATER;
    var again = TaskReasons.of(given.facts(), ALL);
    assertThat(Needs.of(again, new PutOff(tomorrow, Set.of(key)), null, TODAY).isAction()).isTrue();
  }

  /** One of two calls that were put off is over. The other one is still the one that was seen. */
  @Test
  void aCallThatIsOverBringsNothingBack() {
    var given = new Given(Status.REFUSED);
    var left = TaskReasons.of(given.facts(), ALL);
    var keys = Set.of(left.getFirst().key(), "LOCKED " + LATER);
    assertThat(Needs.of(left, new PutOff(TODAY.plusDays(1), keys), null, TODAY).isAction())
        .isFalse();
  }

  /** Nobody can put off work of their own, and a day for the Patient's call is another one. */
  @Test
  void onlyTheCallsThatItIsAboutArePutOff() {
    var given = new Given(Status.REFUSED);
    given.calls = List.of(new Call(MARK, PatientMessage.PROBLEM));
    given.linkEndsOn = TODAY;
    var all = TaskReasons.of(given.facts(), ALL);
    var everyKey = Set.copyOf(all.stream().map(Need::key).filter(key -> key != null).toList());
    var forPatient = Needs.of(all, null, new PutOff(TODAY.plusDays(2), everyKey), TODAY);
    assertThat(forPatient.shown().stream().map(Need::reason))
        .containsExactly(TaskReason.REFUSED, TaskReason.LINK_ENDS);
    var forBoth =
        Needs.of(
            all,
            new PutOff(TODAY.plusDays(3), everyKey),
            new PutOff(TODAY.plusDays(2), everyKey),
            TODAY);
    assertThat(forBoth.shown().stream().map(Need::reason)).containsExactly(TaskReason.LINK_ENDS);
    assertThat(forBoth.callAgainOn()).isEqualTo(TODAY.plusDays(2));
  }

  @Test
  void theVersionIsAnotherOneForAnotherCallAndTellsNoMoment() {
    var given = sent();
    given.news = AddressNews.PROPOSED;
    given.heldSince = SINCE;
    var first = version(given);
    assertThat(first).hasSize(4).isEqualTo(version(given));
    given.heldSince = LATER;
    assertThat(version(given)).isNotEqualTo(first);
    assertThat(TaskReasons.of(given.facts(), ALL).toString()).doesNotContain("2027");
    given.news = null;
    assertThat(version(given)).isNull();
  }

  private static String version(Given given) {
    return Needs.of(TaskReasons.of(given.facts(), ALL), null, null, TODAY)
        .version(CallAbout.OLD_PRACTICE);
  }
}
