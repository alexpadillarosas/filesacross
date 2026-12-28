package com.filesacross.core.settings;

/**
 * A setting as whoever may change it sees it.
 *
 * @param value what counts now
 * @param standard what counts after "Use the standard value"
 * @param standardSource never {@link SettingSource#PRACTICE}
 */
public record ShownSetting(
    Setting setting, int value, SettingSource source, int standard, SettingSource standardSource) {}
