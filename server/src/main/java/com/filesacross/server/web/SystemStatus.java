package com.filesacross.server.web;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/**
 * What both apps show about the system. A problem is an error, never a status here. The release
 * command reads the version, to be sure that the new one is the one that answers (Q-38).
 */
@Schema(requiredProperties = {"status", "version"})
public record SystemStatus(State status, String version) {

  public enum State {
    @JsonProperty("running")
    RUNNING
  }

  /** Answers "running" only when the database answers. */
  public static SystemStatus when(boolean databaseAnswers, String version) {
    if (!databaseAnswers) {
      throw new ProblemException(ProblemCode.DATABASE_UNAVAILABLE);
    }
    return new SystemStatus(State.RUNNING, version);
  }
}
