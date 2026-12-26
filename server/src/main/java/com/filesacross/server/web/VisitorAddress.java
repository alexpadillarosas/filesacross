package com.filesacross.server.web;

import io.vertx.core.http.HttpServerRequest;
import java.net.InetAddress;

/**
 * The address a visitor comes from (Q-47). Only programs on this computer can connect to the
 * server, and in production that is the web proxy, which replaces this header with what it saw
 * itself.
 */
public final class VisitorAddress {

  private static final String HEADER = "X-Forwarded-For";

  private VisitorAddress() {}

  public static InetAddress of(HttpServerRequest request) {
    var forwarded = request.getHeader(HEADER);
    if (forwarded != null) {
      try {
        // The last one was added by the program nearest to us.
        return InetAddress.ofLiteral(forwarded.substring(forwarded.lastIndexOf(',') + 1).strip());
      } catch (IllegalArgumentException _) {
        // Not an address: use the connection itself.
      }
    }
    return InetAddress.ofLiteral(request.remoteAddress().hostAddress());
  }
}
