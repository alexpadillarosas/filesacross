package com.filesacross.server.web;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/** What both apps show about the system. A problem is an error, never a status here. */
@Schema(requiredProperties = "status")
public record SystemStatus(SystemState status) {

  public enum SystemState {
    @JsonProperty("running")
    RUNNING
  }

  /** Answers "running" only when the database answers. */
  public static SystemStatus when(boolean databaseAnswers) {
    if (!databaseAnswers) {
      throw new ProblemException(ProblemCode.DATABASE_UNAVAILABLE);
    }
    return new SystemStatus(SystemState.RUNNING);
  }
}
