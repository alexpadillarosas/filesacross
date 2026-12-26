package com.filesacross.server.web;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

/** The body of every error, as in RFC 9457. It never explains more than the code says. */
@Schema(requiredProperties = {"type", "status", "code"})
public record Problem(String type, int status, String code) {

  public static final String MEDIA_TYPE = "application/problem+json";

  /** For errors of the framework that have no code of their own. */
  private static final String REFUSED = "request-refused";

  public static Problem of(ProblemCode problem) {
    return new Problem("about:blank", problem.status(), problem.code());
  }

  /**
   * The one translation from an HTTP status to a code. Everything that isn't the caller's mistake
   * is an internal error.
   */
  static Problem ofStatus(int status) {
    return switch (status) {
      case 400 -> of(ProblemCode.BAD_REQUEST);
      case 404 -> of(ProblemCode.NOT_FOUND);
      case 405 -> of(ProblemCode.METHOD_NOT_ALLOWED);
      case 413 -> of(ProblemCode.TOO_LARGE);
      case 415 -> of(ProblemCode.UNSUPPORTED_MEDIA_TYPE);
      default ->
          status >= 400 && status < 500
              ? new Problem("about:blank", status, REFUSED)
              : of(ProblemCode.INTERNAL_ERROR);
    };
  }
}
