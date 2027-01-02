package com.filesacross.server.testing;

import static io.restassured.RestAssured.given;

import io.restassured.specification.RequestSpecification;

/** The two web addresses in tests. */
public final class Sites {

  public static final String STAFF_HOST = "app.localhost:15173";
  public static final String STAFF_ORIGIN = "http://" + STAFF_HOST;
  public static final String VISITOR_HOST = "secure.localhost:15174";
  public static final String VISITOR_ORIGIN = "http://" + VISITOR_HOST;

  private Sites() {}

  public static RequestSpecification on(String host) {
    return given().filter(new NoNulls()).header("Host", host).urlEncodingEnabled(false);
  }

  /** The host that serves a path, and the one that must not. */
  public static String hostOf(String path) {
    return path.startsWith("/api/staff/") ? STAFF_HOST : VISITOR_HOST;
  }

  public static String otherHost(String path) {
    return path.startsWith("/api/staff/") ? VISITOR_HOST : STAFF_HOST;
  }
}
