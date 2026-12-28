package com.filesacross.core.history;

import java.time.Instant;
import java.util.UUID;

/**
 * One change of a setting, as the History keeps it.
 *
 * @param by who did it, by the name of now or else the email. Null when nobody is known
 * @param isSupport whether it was the Super Admin, who acted in the practice
 * @param oldSource where the value came from, or one that only a later release knows
 * @param openWork whether the person wanted it to count for what was open
 */
public record SettingChange(
    UUID id,
    Instant at,
    String by,
    boolean isSupport,
    int oldValue,
    int newValue,
    String oldSource,
    String newSource,
    boolean openWork) {}
