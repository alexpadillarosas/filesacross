package com.filesacross.transfers.requests;

import com.filesacross.core.database.LimitedTime;
import com.filesacross.core.database.PracticeScope;
import com.filesacross.core.database.Transactions;
import com.filesacross.core.gate.Action;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.practices.PracticeLock;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.RunningTries;
import com.filesacross.core.signin.SignedIn;
import com.filesacross.transfers.directory.AddressTask;
import com.filesacross.transfers.directory.Calls;
import com.filesacross.transfers.directory.Changes;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Everything that waits for one person of a practice, each once, with one next step (FR-21). {@link
 * TaskReasons} says what a Request needs. What is added here is only which rows that makes: the
 * calls to the Old Practice are one row, those to the Patient another one, and a form is one row
 * for all of its Requests. Beside them stand the addresses that need a second person.
 *
 * <p>Nothing of it is stored, so a task goes by itself as soon as its reason does.
 */
@ApplicationScoped
public class NeedsYou {

  /**
   * A person can have it open in two windows. They are apart from those of the list and the Map.
   */
  private final RunningTries<UUID> ofPerson = new RunningTries<>(2);

  private final RunningTries<PracticeScope> ofPractice = new RunningTries<>(4);

  private final ReadingPlaces places;
  private final Transactions transactions;
  private final Gate gate;
  private final Clock clock;

  public NeedsYou(ReadingPlaces places, Transactions transactions, Gate gate, Clock clock) {
    this.places = places;
    this.transactions = transactions;
    this.gate = gate;
    this.clock = clock;
  }

  /** The gate has already said that this is allowed, and is asked again at the end. */
  public TasksNow of(PracticeScope scope, SignedIn who) {
    return ofPerson.run(
        who.person(),
        () ->
            ofPractice.run(
                scope,
                () ->
                    places.run(() ->
                        LimitedTime.run(
                            transactions,
                            scope,
                            "Showing what needs somebody",
                            connection -> {
                              var tasks = tasks(connection, who);
                              PracticeLock.check(connection, clock, who, Action.SEE_REQUEST);
                              return tasks;
                            }))));
  }

  private TasksNow tasks(Connection connection, SignedIn who) throws SQLException {
    var viewer = Viewer.of(connection, gate, who, clock.instant());
    var tasks = new ArrayList<Task>();
    addRequests(connection, viewer, tasks);
    if (viewer.caller() instanceof Caller.Person person) {
      for (var one : Calls.toDecide(connection, gate, person, who.person())) {
        tasks.add(ofAddress("call-", TaskReason.SECOND_CALL, one));
      }
      for (var one : Changes.toDecide(connection, gate, person, who.person(), viewer.now())) {
        tasks.add(ofAddress("change-", TaskReason.DECIDE_CHANGE, one));
      }
    }
    tasks.sort(order(viewer.today()));
    return new TasksNow(
        List.copyOf(tasks),
        viewer.today(),
        OpenMark.ofTasks(
            tasks, viewer.today(), SettingValues.time(connection, Setting.OPEN_LIST_REFRESH)));
  }

  /** Urgent ones first, then the nearest coming appointment, then the oldest. */
  static Comparator<Task> order(LocalDate today) {
    return Comparator.comparing(Task::isUrgent, Comparator.reverseOrder())
        .thenComparing(
            task -> isComing(task, today) ? task.appointment() : null,
            Comparator.nullsLast(Comparator.naturalOrder()))
        .thenComparing(Task::since)
        .thenComparing(Task::id);
  }

  private static boolean isComing(Task task, LocalDate today) {
    return task.appointment() != null && !task.appointment().isBefore(today);
  }

  private static void addRequests(Connection connection, Viewer viewer, List<Task> tasks)
      throws SQLException {
    var needing = new ArrayList<>(RequestRows.needing(connection, viewer));
    var finished = PatientCalls.ofFinished(connection);
    if (!finished.isEmpty()) {
      RequestRows.withIds(connection, viewer, finished).values().stream()
          .filter(one -> one.needs().isAction())
          .forEach(needing::add);
    }
    var contacts =
        PatientContact.ofAll(
            connection,
            needing.stream()
                .filter(one -> !ofPatient(one).isEmpty())
                .map(ListedRequest::pack)
                .distinct()
                .toList());
    var forms = new HashMap<UUID, ListedRequest>();
    for (var one : needing) {
      var toPatient = ofPatient(one);
      if (!toPatient.isEmpty()) {
        tasks.add(toPatient(one, toPatient, contacts));
      }
      var rest = one.needs().shown().stream().filter(need -> !isToPatient(need)).toList();
      if (rest.isEmpty()) {
        continue;
      }
      if (rest.stream().allMatch(need -> need.reason().isOfForm())) {
        // The same for all of its Requests, so the oldest one stands for them.
        forms.merge(one.pack(), one, NeedsYou::older);
      } else {
        tasks.add(ofRequest(one, rest));
      }
    }
    for (var one : forms.values()) {
      tasks.add(
          ofRequest(one, one.needs().shown().stream().filter(need -> !isToPatient(need)).toList()));
    }
  }

  private static ListedRequest older(ListedRequest one, ListedRequest other) {
    return Comparator.comparing(ListedRequest::createdAt)
                .thenComparing(request -> request.id().toString())
                .compare(one, other)
            <= 0
        ? one
        : other;
  }

  private static boolean isToPatient(Need need) {
    return need.reason().call() == CallAbout.PATIENT;
  }

  private static List<Need> ofPatient(ListedRequest one) {
    return one.needs().shown().stream().filter(NeedsYou::isToPatient).toList();
  }

  private static Task ofRequest(ListedRequest one, List<Need> reasons) {
    var step = reasons.getFirst().reason().step();
    var isCall = reasons.getFirst().reason().call() != null;
    return new Task(
        "request-" + one.id(),
        step,
        isCall,
        one.id(),
        one.pack(),
        one.reference(),
        one.patient(),
        one.oldPractice(),
        null,
        false,
        isCall ? one.oldPractice().phone() : null,
        reasons,
        one.isUrgent(),
        one.appointment(),
        one.createdAt());
  }

  private static Task toPatient(
      ListedRequest one, List<Need> reasons, Map<UUID, PatientContact.Found> contacts) {
    var found = contacts.get(one.pack());
    var contact = found.contact();
    return new Task(
        "patient-" + one.id(),
        TaskStep.PHONE_PATIENT,
        true,
        one.id(),
        one.pack(),
        one.reference(),
        one.patient(),
        one.oldPractice(),
        contact == null ? null : contact.name(),
        found.isSigner(),
        contact == null ? null : contact.phone(),
        reasons,
        one.isUrgent(),
        one.appointment(),
        one.createdAt());
  }

  private static Task ofAddress(String kind, TaskReason reason, AddressTask one) {
    return new Task(
        kind + one.id(),
        reason.step(),
        false,
        null,
        null,
        null,
        null,
        one.entry(),
        null,
        false,
        null,
        List.of(Need.of(reason)),
        false,
        null,
        one.since());
  }
}
