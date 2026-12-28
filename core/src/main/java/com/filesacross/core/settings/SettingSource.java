package com.filesacross.core.settings;

/** Where the value of a setting comes from. The names are stored in the History. */
public enum SettingSource {
  /** The practice chose it for itself. */
  PRACTICE,
  /** The Super Admin chose it, for the platform. */
  PLATFORM,
  /** Nobody changed it since the program came with it. */
  STARTING_VALUE
}
