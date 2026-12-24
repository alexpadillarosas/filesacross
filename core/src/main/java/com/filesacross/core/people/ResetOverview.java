package com.filesacross.core.people;

import com.filesacross.core.invitations.Invitations.Person;
import java.time.Instant;

/**
 * What the Super Admin sees before resetting a Practice Admin.
 *
 * @param checkedPhone the last checked one, or null when there is none
 * @param phoneChanged whether the practice has another number now, which nobody has checked. It can
 *     be a sign that somebody took over the account
 * @param callCountsUntil null without a recorded call that counts now
 */
public record ResetOverview(
    String practiceName,
    Person person,
    String checkedPhone,
    boolean phoneChanged,
    Instant callCountsUntil) {}
