package com.filesacross.server.config;

import java.util.List;

/** Names the settings that stop the start, never their values. */
public class UnsafeSettingsException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  UnsafeSettingsException(List<String> problems) {
    super("FilesAcross did not start. Correct these settings:\n- " + String.join("\n- ", problems));
  }
}
