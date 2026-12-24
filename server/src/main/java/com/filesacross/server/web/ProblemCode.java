package com.filesacross.server.web;

/** The stable error codes. The apps own the wording, so a code never changes its meaning. */
public enum ProblemCode {
  BAD_REQUEST(400, "bad-request"),
  ORIGIN_NOT_ALLOWED(403, "origin-not-allowed"),
  NOT_FOUND(404, "not-found"),
  METHOD_NOT_ALLOWED(405, "method-not-allowed"),
  TOO_LARGE(413, "too-large"),
  UNSUPPORTED_MEDIA_TYPE(415, "unsupported-media-type"),
  INTERNAL_ERROR(500, "internal-error"),
  DATABASE_UNAVAILABLE(503, "database-unavailable");

  private final int status;
  private final String code;

  ProblemCode(int status, String code) {
    this.status = status;
    this.code = code;
  }

  public int status() {
    return status;
  }

  public String code() {
    return code;
  }
}
