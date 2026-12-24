package com.filesacross.server.config;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The settings that come from the environment. Unless the profile is {@code dev} or {@code test},
 * the start stops when one is missing, points to a test address or holds a development password.
 */
public class Settings {

  public static final String STAFF_ORIGIN = "FILESACROSS_STAFF_ORIGIN";
  public static final String VISITOR_ORIGIN = "FILESACROSS_VISITOR_ORIGIN";
  public static final String DB_URL = "FILESACROSS_DB_URL";
  public static final String DB_USER = "FILESACROSS_DB_USER";
  public static final String DB_PASSWORD = "FILESACROSS_DB_PASSWORD";
  public static final String MIGRATION_DB_USER = "FILESACROSS_MIGRATION_DB_USER";
  public static final String MIGRATION_DB_PASSWORD = "FILESACROSS_MIGRATION_DB_PASSWORD";

  /** Every password in this public repository starts with this. */
  static final String DEVELOPMENT_PASSWORD_START = "dev-only-";

  private static final int SHORTEST_PASSWORD = 20;
  private static final Set<String> BUILDING_PROFILES = Set.of("dev", "test");
  private static final Pattern DATABASE_URL =
      Pattern.compile("jdbc:postgresql://[^/:?]+(:(?<port>\\d+))?/[^?]+(\\?.*)?");

  /** The database ports of the development and browser-test databases. */
  private static final Set<String> DEVELOPMENT_DATABASE_PORTS = Set.of("54329", "54330");

  private static final Pattern TEST_HOST =
      Pattern.compile(
          "([\\d.]+|\\[.*|.*:.*|[^.]+|(.*\\.)?(localhost|local|test|example|invalid|internal)"
              + "|(.*\\.)?example\\.(com|net|org))");

  private final Map<String, String> values;
  private final boolean production;

  Settings(Map<String, String> values, String profile) {
    this.values = Map.copyOf(values);
    this.production = !BUILDING_PROFILES.contains(profile);
  }

  public static Settings fromEnvironment() {
    var environment = System.getenv();
    return new Settings(
        environment,
        System.getProperty("quarkus.profile", environment.getOrDefault("QUARKUS_PROFILE", "prod")));
  }

  public String get(String name) {
    return values.getOrDefault(name, "");
  }

  public void checkForServer() {
    var problems = new ArrayList<String>();
    checkOrigin(STAFF_ORIGIN, problems);
    checkOrigin(VISITOR_ORIGIN, problems);
    if (present(STAFF_ORIGIN) && get(STAFF_ORIGIN).equalsIgnoreCase(get(VISITOR_ORIGIN))) {
      problems.add(VISITOR_ORIGIN + " must differ from " + STAFF_ORIGIN);
    }
    checkDatabase(DB_USER, DB_PASSWORD, problems);
    stopOn(problems);
  }

  public void checkForMigration() {
    var problems = new ArrayList<String>();
    checkDatabase(MIGRATION_DB_USER, MIGRATION_DB_PASSWORD, problems);
    stopOn(problems);
  }

  private void checkOrigin(String name, List<String> problems) {
    if (missing(name, problems) || !production) {
      return;
    }
    if (!isPublicHttpsOrigin(get(name))) {
      problems.add(name + " must be a public https address without a path");
    }
  }

  private static boolean isPublicHttpsOrigin(String value) {
    try {
      var address = URI.create(value);
      var host = address.getHost();
      return host != null
          && value.equals("https://" + host)
          && !TEST_HOST.matcher(host.toLowerCase(Locale.ROOT)).matches();
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  private void checkDatabase(String userName, String passwordName, List<String> problems) {
    if (!missing(DB_URL, problems) && production) {
      var url = DATABASE_URL.matcher(get(DB_URL));
      if (!url.matches()) {
        problems.add(DB_URL + " must look like jdbc:postgresql://host:port/database");
      } else if (url.group("port") != null
          && DEVELOPMENT_DATABASE_PORTS.contains(url.group("port"))) {
        problems.add(DB_URL + " points to a development database");
      }
    }
    missing(userName, problems);
    if (!missing(passwordName, problems) && production) {
      var password = get(passwordName);
      if (password.startsWith(DEVELOPMENT_PASSWORD_START)) {
        problems.add(passwordName + " is a development password");
      } else if (password.length() < SHORTEST_PASSWORD) {
        problems.add(passwordName + " is shorter than " + SHORTEST_PASSWORD + " characters");
      }
    }
  }

  private boolean missing(String name, List<String> problems) {
    if (present(name)) {
      return false;
    }
    problems.add(name + " is missing");
    return true;
  }

  private boolean present(String name) {
    return !get(name).isBlank();
  }

  private static void stopOn(List<String> problems) {
    if (!problems.isEmpty()) {
      throw new UnsafeSettingsException(problems);
    }
  }
}
