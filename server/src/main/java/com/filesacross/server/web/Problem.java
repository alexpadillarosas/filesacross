package com.filesacross.server.web;

import org.eclipse.microprofile.openapi.annotations.media.Schema;

/** The body of every error, as in RFC 9457. It never explains more than the code says. */
@Schema(requiredProperties = {"type", "status", "code"})
public record Problem(String type, int status, String code) {

  public static final String MEDIA_TYPE = "application/problem+json";

  static Problem of(int status, String code) {
    return new Problem("about:blank", status, code);
  }
}
