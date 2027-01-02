package com.filesacross.server.config;

import com.filesacross.core.access.LinkKeys;
import com.filesacross.core.email.SendingAddress;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * The settings that come from the environment. Unless the profile is {@code dev} or {@code test},
 * the start stops when one is missing, points to a test address or holds a development password.
 */
public class Settings {

  public static final String STAFF_ORIGIN = "FILESACROSS_STAFF_ORIGIN";
  public static final String VISITOR_ORIGIN = "FILESACROSS_VISITOR_ORIGIN";
  public static final String VERSION = "FILESACROSS_VERSION";
  public static final String DB_URL = "FILESACROSS_DB_URL";
  public static final String DB_USER = "FILESACROSS_DB_USER";
  public static final String DB_PASSWORD = "FILESACROSS_DB_PASSWORD";
  public static final String MIGRATION_DB_USER = "FILESACROSS_MIGRATION_DB_USER";
  public static final String MIGRATION_DB_PASSWORD = "FILESACROSS_MIGRATION_DB_PASSWORD";

  public static final String DISPOSAL_DB_USER = "FILESACROSS_DISPOSAL_DB_USER";
  public static final String DISPOSAL_DB_PASSWORD = "FILESACROSS_DISPOSAL_DB_PASSWORD";

  /** How the secrets of authenticator apps are encrypted: a key of its own, or {@link #AWS_KMS}. */
  public static final String AUTHENTICATOR_KEY = "FILESACROSS_AUTHENTICATOR_KEY";

  /**
   * The only value that production accepts for it. The key itself then never leaves AWS (AD-13).
   */
  public static final String AWS_KMS = "aws-kms";

  /**
   * Where emails go: {@link #AWS_SES}, or a folder on this computer in which each one becomes a
   * file. Production accepts only the first, and development only the second.
   */
  public static final String EMAIL = "FILESACROSS_EMAIL";

  public static final String AWS_SES = "aws-ses";

  /**
   * Where files such as signed forms lie: {@link #AWS_S3}, or a folder on this computer. As above,
   * production accepts only the first, and development only the second.
   */
  public static final String FILES = "FILESACROSS_FILES";

  public static final String AWS_S3 = "aws-s3";

  /**
   * Where browsers send files to. Empty means that nobody can, and that is the only thing that
   * production should have until everything exists that a file goes through afterwards (D-94,
   * open). Otherwise it is {@link #AWS_S3} there, and in development the address of a store on this
   * computer.
   */
  public static final String UPLOADS = "FILESACROSS_UPLOADS";

  /** What {@link #UPLOADS} says. */
  public enum Uploads {
    OFF,
    /** What was sent before is still removed from the store. */
    OFF_IN_PRODUCTION,
    AWS,
    LOCAL
  }

  /**
   * Whether a form can be emailed to whoever signs it. Empty means no. Production accepts nothing
   * else, until there is a privacy notice for whoever gets one. Only another version of the program
   * can change that.
   */
  public static final String FORM_BY_EMAIL = "FILESACROSS_FORM_BY_EMAIL_ENABLED";

  /**
   * Whether Staff can print a form and attach the signed paper. Empty means no. Production accepts
   * nothing else, until a lawyer has read the words on that paper (T-19). Only another version of
   * the program can change that.
   */
  public static final String PAPER_FORM = "FILESACROSS_PAPER_FORM_ENABLED";

  /**
   * Whether practices have a public page, where anybody can start. Empty means no, and {@code open}
   * yes. Production accepts nothing but empty, so neither a screen nor a line in the settings of
   * the server can open one. Only another version of the program can: it takes this refusal away
   * once the whole form behind the page is finished, and the privacy notice for it is there.
   */
  public static final String PUBLIC_PAGES = "FILESACROSS_PUBLIC_PAGES";

  private static final String NO_EMAILS = "no form can be emailed yet";
  private static final String NO_PAPER = "no form can be signed on paper yet";

  private static final Pattern LOCAL_STORE =
      Pattern.compile("https?://127\\.0\\.0\\.1:\\d{1,5}/[a-z][a-z-]{1,40}");

  /** The one address that every email comes from (AD-9). */
  public static final String SENDING_ADDRESS = "FILESACROSS_SENDING_ADDRESS";

  /**
   * The secret key for the links with which visitors send files, and its number. Whoever replaces
   * it raises the number, and keeps the old one as {@link #LINK_KEY_BEFORE} for what was sent with
   * it.
   */
  public static final String LINK_KEY_VERSION = "FILESACROSS_LINK_KEY_VERSION";

  public static final String LINK_KEY = "FILESACROSS_LINK_KEY";
  public static final String LINK_KEY_BEFORE = "FILESACROSS_LINK_KEY_BEFORE";

  /** The roles with a password that infra/database/create-roles.sh creates. */
  static final String APPLICATION_ROLE = "filesacross_app";

  static final String MIGRATION_ROLE = "filesacross_migrator";
  static final String DISPOSAL_ROLE = "filesacross_disposal";

  /** Every password in this public repository starts with this. */
  static final String DEVELOPMENT_PASSWORD_START = "dev-only-";

  /** As in infra/server/bin/filesacross-release: the version and the full commit. */
  private static final Pattern RELEASE = Pattern.compile("\\d+\\.\\d+\\.\\d+-[0-9a-f]{40}");

  private static final int SHORTEST_PASSWORD = 20;
  private static final Set<String> BUILDING_PROFILES = Set.of("dev", "test");
  private static final Pattern DATABASE_URL =
      Pattern.compile("jdbc:postgresql://[^/:?]+(:(?<port>\\d+))?/[^?]+(\\?.*)?");

  /** The database ports of start.sh and of the checks that start their own system. */
  private static final Set<String> DEVELOPMENT_DATABASE_PORTS = Set.of("24329", "24330", "24331");

  private static final Pattern LINK_KEY_FORM =
      Pattern.compile("[A-Za-z0-9]{" + LinkKeys.SHORTEST + ",128}");

  private static final Pattern TEST_HOST =
      Pattern.compile(
          "([\\d.]+|\\[.*|.*:.*|[^.]+|(.*\\.)?(localhost|local|test|example|invalid|internal)"
              + "|(.*\\.)?example\\.(com|net|org))");

  /** Every link in an email goes there (AD-9). */
  private static final Pattern OUR_HOST = Pattern.compile("([a-z0-9-]+\\.)*filesacross\\.com");

  /**
   * Other names that Quarkus would believe before the checked settings, also with a profile in
   * front. Written with capitals and underscores, as environment variables are.
   */
  private static final Pattern OVERRIDE =
      Pattern.compile(
          "(_[A-Z0-9_]+_)?(QUARKUS_DATASOURCE_.+|QUARKUS_HTTP_HOST|QUARKUS_CONFIG_.+"
              + "|SMALLRYE_CONFIG_.+|(?<ours>FILESACROSS_.+))");

  private final Map<String, String> values;
  private final Set<String> javaProperties;
  private final List<String> files;
  private final boolean production;

  Settings(
      Map<String, String> values, Set<String> javaProperties, List<String> files, String profile) {
    this.values = Map.copyOf(values);
    this.javaProperties = Set.copyOf(javaProperties);
    this.files = List.copyOf(files);
    this.production = isProduction(profile);
  }

  public static Settings fromEnvironment() {
    var environment = System.getenv();
    return new Settings(
        environment,
        System.getProperties().stringPropertyNames(),
        filesIn(Path.of(System.getProperty("user.dir"))),
        System.getProperty("quarkus.profile", environment.getOrDefault("QUARKUS_PROFILE", "prod")));
  }

  private static boolean isProduction(String profile) {
    return !BUILDING_PROFILES.contains(profile);
  }

  /** Whether emails really leave. Asked again when the server starts, by whatever way. */
  public static boolean sendsEmail(String email, String profile) {
    if (email.equals(AWS_SES) != isProduction(profile)) {
      throw new UnsafeSettingsException(List.of(whyWrong(email)));
    }
    return email.equals(AWS_SES);
  }

  /** Whether files really go to AWS. Asked again, as above. */
  public static boolean keepsFilesAtAws(String files, String profile) {
    if (files.equals(AWS_S3) != isProduction(profile)) {
      throw new UnsafeSettingsException(List.of(whyWrongFiles(files)));
    }
    return files.equals(AWS_S3);
  }

  /** Asked again, as above. */
  public static Uploads uploads(String uploads, String profile) {
    var problem = whyWrongUploads(uploads, isProduction(profile));
    if (problem != null) {
      throw new UnsafeSettingsException(List.of(problem));
    }
    if (uploads.isEmpty()) {
      return isProduction(profile) ? Uploads.OFF_IN_PRODUCTION : Uploads.OFF;
    }
    return isProduction(profile) ? Uploads.AWS : Uploads.LOCAL;
  }

  /** Null when it is right. */
  private static String whyWrongUploads(String uploads, boolean isProduction) {
    if (uploads.isEmpty()
        || (isProduction ? uploads.equals(AWS_S3) : LOCAL_STORE.matcher(uploads).matches())) {
      return null;
    }
    return isProduction
        ? UPLOADS + " must be empty or " + AWS_S3 + ": another store is only for development"
        : UPLOADS
            + " must be empty or a store on this computer, such as"
            + " http://127.0.0.1:24332/incoming";
  }

  /** Asked again, as above. */
  public static boolean emailsForms(String enabled, String profile) {
    return isOn(FORM_BY_EMAIL, NO_EMAILS, enabled, profile);
  }

  /** Asked again, as above. */
  public static boolean takesPaperForms(String enabled, String profile) {
    return isOn(PAPER_FORM, NO_PAPER, enabled, profile);
  }

  private static boolean isOn(String name, String why, String enabled, String profile) {
    var problem = whyWrongSwitch(name, why, enabled, isProduction(profile));
    if (problem != null) {
      throw new UnsafeSettingsException(List.of(problem));
    }
    return enabled.equals("true");
  }

  /** Null when it is right. */
  private static String whyWrongSwitch(
      String name, String why, String enabled, boolean isProduction) {
    if (enabled.isEmpty() || enabled.equals("false") || enabled.equals("true") && !isProduction) {
      return null;
    }
    return isProduction ? name + " must be empty: " + why : name + " must be true, false or empty";
  }

  /** Asked again, as above. */
  public static boolean opensPublicPages(String value, String profile) {
    var problem = whyWrongPages(value, isProduction(profile));
    if (problem != null) {
      throw new UnsafeSettingsException(List.of(problem));
    }
    return value.equals("open");
  }

  /** Null when it is right. */
  private static String whyWrongPages(String value, boolean isProduction) {
    if (value.isEmpty() || value.equals("open") && !isProduction) {
      return null;
    }
    return isProduction
        ? PUBLIC_PAGES
            + " must be empty: no public page can be opened before its whole form and the privacy"
            + " notice for it are finished"
        : PUBLIC_PAGES + " must be open or empty";
  }

  /** Asked again, as above. */
  public static void checkLinkKey(String key, String profile) {
    if (isProduction(profile)) {
      var problem = whyWrongKey(LINK_KEY, key);
      if (problem != null) {
        throw new UnsafeSettingsException(List.of(problem));
      }
    }
  }

  /** Null when it is random enough for production, as far as anybody can see. */
  private static String whyWrongKey(String name, String key) {
    if (key.startsWith(DEVELOPMENT_PASSWORD_START)) {
      return name + " is a development key";
    }
    return LINK_KEY_FORM.matcher(key).matches()
        ? null
        : name + " must be at least " + LinkKeys.SHORTEST + " letters and digits";
  }

  private void checkLinkKeys(List<String> problems) {
    if (!missing(LINK_KEY_VERSION, problems) && !get(LINK_KEY_VERSION).matches("[1-9][0-9]{0,5}")) {
      problems.add(LINK_KEY_VERSION + " must be a number from 1 on");
    }
    if (!missing(LINK_KEY, problems) && production) {
      Stream.of(LINK_KEY, LINK_KEY_BEFORE)
          .filter(this::present)
          .map(name -> whyWrongKey(name, get(name)))
          .filter(Objects::nonNull)
          .forEach(problems::add);
    }
  }

  private static String whyWrong(String email) {
    return email.equals(AWS_SES)
        ? EMAIL + " must be a folder: development can never send an email"
        : EMAIL + " must be " + AWS_SES + ": a folder is only for development";
  }

  private static String whyWrongFiles(String files) {
    return files.equals(AWS_S3)
        ? FILES + " must be a folder: development can never reach the files of production"
        : FILES + " must be " + AWS_S3 + ": a folder is only for development";
  }

  /** The files that Quarkus reads by itself in the folder where the server is started. */
  static List<String> filesIn(Path folder) {
    var found = new ArrayList<String>();
    if (Files.exists(folder.resolve(".env"))) {
      found.add(".env");
    }
    var names = folder.resolve("config").toFile().list();
    for (var name : names == null ? new String[0] : names) {
      if (name.startsWith("application")) {
        found.add("config/" + name);
      }
    }
    return found;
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
    checkDatabase(DB_USER, APPLICATION_ROLE, DB_PASSWORD, problems);
    checkAuthenticatorKey(problems);
    checkEmail(problems);
    checkLinkKeys(problems);
    if (!missing(FILES, problems) && get(FILES).equals(AWS_S3) != production) {
      problems.add(whyWrongFiles(get(FILES)));
    }
    var wrongUploads = whyWrongUploads(get(UPLOADS), production);
    if (wrongUploads != null) {
      problems.add(wrongUploads);
    }
    var wrongForms = whyWrongSwitch(FORM_BY_EMAIL, NO_EMAILS, get(FORM_BY_EMAIL), production);
    if (wrongForms != null) {
      problems.add(wrongForms);
    }
    var wrongPapers = whyWrongSwitch(PAPER_FORM, NO_PAPER, get(PAPER_FORM), production);
    if (wrongPapers != null) {
      problems.add(wrongPapers);
    }
    var wrongPages = whyWrongPages(get(PUBLIC_PAGES), production);
    if (wrongPages != null) {
      problems.add(wrongPages);
    }
    for (var name :
        List.of(
            STAFF_ORIGIN,
            VISITOR_ORIGIN,
            DB_URL,
            DB_USER,
            DB_PASSWORD,
            AUTHENTICATOR_KEY,
            EMAIL,
            SENDING_ADDRESS,
            FILES,
            UPLOADS,
            LINK_KEY_VERSION,
            LINK_KEY,
            LINK_KEY_BEFORE)) {
      if (get(name).contains("${")) {
        problems.add(name + " must not contain ${, which Quarkus would try to fill in");
      }
    }
    if (production) {
      checkVersion(problems);
      checkOverrides(problems);
    }
    stopOn(problems);
  }

  public void checkForMigration() {
    var problems = new ArrayList<String>();
    checkDatabase(MIGRATION_DB_USER, MIGRATION_ROLE, MIGRATION_DB_PASSWORD, problems);
    stopOn(problems);
  }

  /** For the private command that creates or resets the Super Admin. */
  public void checkForAccount() {
    var problems = new ArrayList<String>();
    checkOrigin(STAFF_ORIGIN, problems);
    checkDatabase(MIGRATION_DB_USER, MIGRATION_ROLE, MIGRATION_DB_PASSWORD, problems);
    stopOn(problems);
  }

  /** For the private command that deletes. */
  public void checkForDisposal() {
    var problems = new ArrayList<String>();
    checkDatabase(DISPOSAL_DB_USER, DISPOSAL_ROLE, DISPOSAL_DB_PASSWORD, problems);
    stopOn(problems);
  }

  private void checkAuthenticatorKey(List<String> problems) {
    if (!missing(AUTHENTICATOR_KEY, problems)
        && production
        && !get(AUTHENTICATOR_KEY).equals(AWS_KMS)) {
      problems.add(
          AUTHENTICATOR_KEY + " must be " + AWS_KMS + ": a key of its own is only for development");
    }
  }

  private void checkEmail(List<String> problems) {
    if (!missing(EMAIL, problems) && get(EMAIL).equals(AWS_SES) != production) {
      problems.add(whyWrong(get(EMAIL)));
    }
    if (!missing(SENDING_ADDRESS, problems) && !SendingAddress.isOurs(get(SENDING_ADDRESS))) {
      problems.add(SENDING_ADDRESS + " must be an address at filesacross.com");
    }
  }

  private void checkVersion(List<String> problems) {
    if (!missing(VERSION, problems) && !RELEASE.matcher(get(VERSION)).matches()) {
      problems.add(VERSION + " must be a version and a full commit");
    }
  }

  private void checkOrigin(String name, List<String> problems) {
    if (missing(name, problems)) {
      return;
    }
    if (!isOrigin(get(name))) {
      problems.add(name + " must be a web address without a path, starting with http or https");
    } else if (production && !isPublicHttpsOrigin(get(name))) {
      problems.add(name + " must be a public https address without a path");
    } else if (production && !OUR_HOST.matcher(URI.create(get(name)).getHost()).matches()) {
      problems.add(name + " must be at filesacross.com, where every link in an email goes");
    }
  }

  private static boolean isOrigin(String value) {
    try {
      var address = URI.create(value);
      return address.getHost() != null
          && value.matches("https?://.*")
          && value.equals(address.getScheme() + "://" + address.getAuthority());
    } catch (IllegalArgumentException e) {
      return false;
    }
  }

  /** Browsers write a host without capitals, and a last dot would make it a different one. */
  private static boolean isPublicHttpsOrigin(String value) {
    var host = URI.create(value).getHost();
    return value.equals("https://" + host.toLowerCase(Locale.ROOT))
        && !host.endsWith(".")
        && !TEST_HOST.matcher(host).matches();
  }

  private void checkOverrides(List<String> problems) {
    for (var name : new TreeSet<>(values.keySet())) {
      var override = OVERRIDE.matcher(asVariable(name));
      if (override.matches() && !(override.group("ours") != null && name.startsWith("FILES"))) {
        problems.add(name + " must not be set: it would replace a checked setting");
      }
    }
    for (var file : files) {
      problems.add("The file " + file + " must not exist: it could replace a checked setting");
    }
    for (var name : new TreeSet<>(javaProperties)) {
      if (OVERRIDE.matcher(asVariable(name)).matches()) {
        problems.add("-D" + name + " must not be set: it would replace a checked setting");
      }
    }
  }

  private static String asVariable(String name) {
    return name.replaceAll("[^A-Za-z0-9]", "_").toUpperCase(Locale.ROOT);
  }

  private void checkDatabase(
      String userName, String role, String passwordName, List<String> problems) {
    if (!missing(DB_URL, problems) && production) {
      var url = DATABASE_URL.matcher(get(DB_URL));
      if (!url.matches()) {
        problems.add(DB_URL + " must look like jdbc:postgresql://host:port/database");
      } else if (url.group("port") != null
          && DEVELOPMENT_DATABASE_PORTS.contains(url.group("port"))) {
        problems.add(DB_URL + " points to a development database");
      }
    }
    if (!missing(userName, problems) && production && !get(userName).equals(role)) {
      problems.add(userName + " must be " + role);
    }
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
