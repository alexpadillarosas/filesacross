package com.filesacross.transfers.requests;

import com.filesacross.core.details.TimeZones;
import com.filesacross.core.gate.Caller;
import com.filesacross.core.gate.Decision;
import com.filesacross.core.gate.Gate;
import com.filesacross.core.settings.Setting;
import com.filesacross.core.settings.SettingValues;
import com.filesacross.core.signin.Sessions;
import com.filesacross.core.signin.SignedIn;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;

/**
 * For whom Requests are read, and at which moment. So every list says the same to the same person.
 *
 * @param caller who that is now, with the condition of the practice
 * @param zone of the practice
 * @param today there
 * @param allowed the reasons whose step this person can take. Nobody sees a task that the server
 *     would refuse
 * @param weekdaysUntilCall for how many full weekdays a Request stays unopened before somebody
 *     phones
 * @param links what is the same for every link of the practice
 */
record Viewer(
    Caller caller,
    Instant now,
    ZoneId zone,
    LocalDate today,
    Set<TaskReason> allowed,
    int weekdaysUntilCall,
    LinkEnds.Rules links) {

  static Viewer of(Connection connection, Gate gate, SignedIn who, Instant now)
      throws SQLException {
    var caller = Sessions.callerNow(connection, who, now);
    var allowed = EnumSet.noneOf(TaskReason.class);
    Arrays.stream(TaskReason.values())
        .filter(reason -> gate.decide(caller, reason.action()) == Decision.ALLOWED)
        .forEach(allowed::add);
    var zone = ZoneId.of("Australia/Sydney");
    return new Viewer(
        caller,
        now,
        zone,
        LocalDate.ofInstant(now, zone),
        Collections.unmodifiableSet(allowed),
        SettingValues.count(connection, Setting.NOT_OPENED_CALL),
        LinkEnds.Rules.now(connection));
  }
}
