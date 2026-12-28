package com.filesacross.server.web;

import io.quarkus.vertx.http.runtime.filters.Filters;
import io.vertx.core.http.HttpMethod;
import io.vertx.core.json.JsonObject;
import io.vertx.ext.web.Router;
import io.vertx.ext.web.RoutingContext;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import java.net.URI;
import java.util.Map;
import java.util.Set;
import org.eclipse.microprofile.config.inject.ConfigProperty;

/**
 * Stands before every endpoint. Each web address reaches only its own API, a change must come from
 * that same address, and every answer carries the security headers. Anything not listed here is
 * "not found" (AD-2, Q-48). Visitors can't call without end: see {@link CallLimit}.
 */
@ApplicationScoped
class RequestGuard {

  private static final int BEFORE_EVERYTHING = 10_000;
  private static final Set<HttpMethod> READING =
      Set.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS);

  /**
   * What a browser says about a call that another site made. The page of a visitor never makes one,
   * and nobody goes to the API itself. Without this, another site could use up the calls of a whole
   * waiting room. A browser that says nothing is let through.
   */
  private static final Set<String> OF_OTHERS = Set.of("cross-site", "same-site");

  private static final Map<String, String> SECURITY_HEADERS =
      Map.of(
          "Cache-Control", "no-store",
          "Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'",
          "Cross-Origin-Resource-Policy", "same-origin",
          "Referrer-Policy", "no-referrer",
          "Strict-Transport-Security", "max-age=31536000",
          "X-Content-Type-Options", "nosniff",
          "X-Frame-Options", "DENY");

  private record Site(String origin, String host, String apiPath) {
    static Site of(String origin, String apiPath) {
      return new Site(origin, URI.create(origin).getAuthority(), apiPath);
    }
  }

  /**
   * The running version, for infra/server/bin/filesacross-release, which asks on the server itself
   * (Q-38). The web proxy removes it, so visitors don't see it.
   */
  private static final String VERSION_HEADER = "FilesAcross-Version";

  private final Site staff;
  private final Site visitor;
  private final String version;
  private final UnexpectedErrors unexpectedErrors;
  private final CallLimit calls;

  RequestGuard(
      @ConfigProperty(name = "filesacross.staff-origin") String staffOrigin,
      @ConfigProperty(name = "filesacross.visitor-origin") String visitorOrigin,
      @ConfigProperty(name = "filesacross.version") String version,
      UnexpectedErrors unexpectedErrors,
      CallLimit calls) {
    this.staff = Site.of(staffOrigin, "/api/staff/");
    this.visitor = Site.of(visitorOrigin, "/api/visitor/");
    this.version = version;
    this.unexpectedErrors = unexpectedErrors;
    this.calls = calls;
  }

  void guardRequests(@Observes Filters filters) {
    filters.register(this::guard, BEFORE_EVERYTHING);
  }

  /** Errors outside the endpoints. The framework's own handler would log the address and detail. */
  void answerFailures(@Observes Router router) {
    router.route().order(Integer.MIN_VALUE).failureHandler(this::fail);
  }

  private void guard(RoutingContext context) {
    var request = context.request();
    SECURITY_HEADERS.forEach(context.response()::putHeader);
    context.response().putHeader(VERSION_HEADER, version);

    var site = siteOf(request.getHeader("Host"));
    if (site == null || !context.normalizedPath().startsWith(site.apiPath())) {
      answer(context, Problem.of(ProblemCode.NOT_FOUND));
    } else if (!READING.contains(request.method())
        && !site.origin().equals(request.getHeader("Origin"))) {
      answer(context, Problem.of(ProblemCode.ORIGIN_NOT_ALLOWED));
    } else if (site == visitor && isOfAnother(request.getHeader("Sec-Fetch-Site"))) {
      answer(context, Problem.of(ProblemCode.ORIGIN_NOT_ALLOWED));
    } else if (site == visitor && !calls.allows(VisitorAddress.of(request))) {
      context.response().putHeader("Retry-After", "" + calls.secondsUntilNext());
      answer(context, Problem.of(ProblemCode.TOO_MANY_CALLS));
    } else {
      context.next();
    }
  }

  private static boolean isOfAnother(String fetchSite) {
    return fetchSite != null && OF_OTHERS.contains(fetchSite);
  }

  private Site siteOf(String host) {
    if (staff.host().equalsIgnoreCase(host)) {
      return staff;
    }
    return visitor.host().equalsIgnoreCase(host) ? visitor : null;
  }

  private void fail(RoutingContext context) {
    var status = context.statusCode();
    if (context.failure() != null && (status < 400 || status >= 500)) {
      unexpectedErrors.record(context.failure());
    } else if (status < 400 || status >= 500) {
      unexpectedErrors.record(status);
    }

    var response = context.response();
    if (response.ended()) {
      return;
    }
    if (response.headWritten()) {
      // Part of another answer has left. Ending it properly would make it look complete.
      response.reset();
    } else {
      answer(context, Problem.ofStatus(status));
    }
  }

  private static void answer(RoutingContext context, Problem problem) {
    context
        .response()
        .setStatusCode(problem.status())
        .putHeader("Content-Type", Problem.MEDIA_TYPE)
        .end(JsonObject.mapFrom(problem).toBuffer());
  }
}
