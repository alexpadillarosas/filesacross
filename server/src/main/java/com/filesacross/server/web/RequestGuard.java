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
 * "not found" (AD-2, Q-48).
 */
@ApplicationScoped
class RequestGuard {

  private static final int BEFORE_EVERYTHING = 10_000;
  private static final Set<HttpMethod> READING =
      Set.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS);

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

  private final Site staff;
  private final Site visitor;
  private final UnexpectedErrors unexpectedErrors;

  RequestGuard(
      @ConfigProperty(name = "filesacross.staff-origin") String staffOrigin,
      @ConfigProperty(name = "filesacross.visitor-origin") String visitorOrigin,
      UnexpectedErrors unexpectedErrors) {
    this.staff = Site.of(staffOrigin, "/api/staff/");
    this.visitor = Site.of(visitorOrigin, "/api/visitor/");
    this.unexpectedErrors = unexpectedErrors;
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

    var site = siteOf(request.getHeader("Host"));
    if (site == null || !context.normalizedPath().startsWith(site.apiPath())) {
      answer(context, ProblemCode.NOT_FOUND.status(), ProblemCode.NOT_FOUND.code());
    } else if (!READING.contains(request.method())
        && !site.origin().equals(request.getHeader("Origin"))) {
      answer(
          context, ProblemCode.ORIGIN_NOT_ALLOWED.status(), ProblemCode.ORIGIN_NOT_ALLOWED.code());
    } else {
      context.next();
    }
  }

  private Site siteOf(String host) {
    if (staff.host().equalsIgnoreCase(host)) {
      return staff;
    }
    return visitor.host().equalsIgnoreCase(host) ? visitor : null;
  }

  private void fail(RoutingContext context) {
    if (context.response().ended()) {
      return;
    }
    var status = context.statusCode();
    if (status >= 400 && status < 500) {
      answer(context, status, ProblemCode.BAD_REQUEST.code());
      return;
    }
    if (context.failure() != null) {
      unexpectedErrors.record(context.failure());
    }
    answer(context, ProblemCode.INTERNAL_ERROR.status(), ProblemCode.INTERNAL_ERROR.code());
  }

  private static void answer(RoutingContext context, int status, String code) {
    context
        .response()
        .setStatusCode(status)
        .putHeader("Content-Type", Problem.MEDIA_TYPE)
        .end(JsonObject.mapFrom(Problem.of(status, code)).toBuffer());
  }
}
