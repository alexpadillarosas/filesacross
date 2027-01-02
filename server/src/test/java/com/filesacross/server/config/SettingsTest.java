package com.filesacross.server.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Q-29 for the server. */
class SettingsTest {

  private static final Map<String, String> GOOD =
      Map.ofEntries(
          Map.entry(Settings.EMAIL, Settings.AWS_SES),
          Map.entry(Settings.SENDING_ADDRESS, "no-reply@filesacross.com"),
          Map.entry(Settings.FILES, Settings.AWS_S3),
          Map.entry(Settings.AUTHENTICATOR_KEY, Settings.AWS_KMS),
          Map.entry(Settings.LINK_KEY_VERSION, "2"),
          Map.entry(Settings.LINK_KEY, "InventedKey".repeat(5)),
          Map.entry(Settings.LINK_KEY_BEFORE, "OlderInventedKey".repeat(3)),
          Map.entry(Settings.VERSION, "1.0.0-0123456789abcdef0123456789abcdef01234567"),
          Map.entry(Settings.STAFF_ORIGIN, "https://app.filesacross.com"),
          Map.entry(Settings.VISITOR_ORIGIN, "https://secure.filesacross.com"),
          Map.entry(Settings.DB_URL, "jdbc:postgresql://127.0.0.1:5432/filesacross"),
          Map.entry(Settings.DB_USER, "filesacross_app"),
          Map.entry(Settings.DB_PASSWORD, "invented-value-for-this-test"),
          Map.entry(Settings.DISPOSAL_DB_USER, "filesacross_disposal"),
          Map.entry(Settings.DISPOSAL_DB_PASSWORD, "invented-value-for-this-test"),
          Map.entry(Settings.MIGRATION_DB_USER, "filesacross_migrator"),
          Map.entry(Settings.MIGRATION_DB_PASSWORD, "invented-value-for-this-test"));

  @Test
  void acceptsCompleteProductionSettings() {
    var settings = new Settings(GOOD, Set.of(), List.of(), "prod");

    assertThatCode(settings::checkForServer).doesNotThrowAnyException();
    assertThatCode(settings::checkForMigration).doesNotThrowAnyException();
    assertThatCode(settings::checkForAccount).doesNotThrowAnyException();
    assertThatCode(settings::checkForDisposal).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        Settings.STAFF_ORIGIN,
        Settings.VISITOR_ORIGIN,
        Settings.DB_URL,
        Settings.DB_USER,
        Settings.DB_PASSWORD,
        Settings.AUTHENTICATOR_KEY,
        Settings.EMAIL,
        Settings.SENDING_ADDRESS,
        Settings.FILES,
        Settings.LINK_KEY_VERSION,
        Settings.LINK_KEY
      })
  void namesAMissingSettingInEveryProfile(String name) {
    for (var profile : List.of("prod", "dev", "test")) {
      for (var value : new String[] {null, " "}) {
        assertThatThrownBy(() -> with(name, value, profile).checkForServer())
            .isInstanceOf(UnsafeSettingsException.class)
            .hasMessageContaining(name + " is missing");
      }
    }
  }

  /** Nobody can guess a link as long as nobody can guess the key that makes them. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "dev-only-link-key",
        "dev-only-link-key-that-is-long-enough-for-anything",
        "Invented42LettersAndDigitsAreStillTooShort",
        "InventedKeyForTheseTests-0123456789-InventedKey"
      })
  void refusesALinkKeyThatSomebodyCouldGuessWithoutRepeatingIt(String key) {
    for (var name : List.of(Settings.LINK_KEY, Settings.LINK_KEY_BEFORE)) {
      assertThatThrownBy(() -> with(name, key, "prod").checkForServer())
          .hasMessageContaining(name)
          .hasMessageNotContaining(key);
      assertThatCode(() -> with(name, key, "dev").checkForServer()).doesNotThrowAnyException();
    }
    assertThatThrownBy(() -> Settings.checkLinkKey(key, "prod"))
        .isInstanceOf(UnsafeSettingsException.class)
        .hasMessageNotContaining(key);
    assertThatCode(() -> Settings.checkLinkKey(key, "test")).doesNotThrowAnyException();
  }

  @Test
  void theFirstLinkKeyHasNoneBeforeIt() {
    assertThatCode(() -> with(Settings.LINK_KEY_BEFORE, null, "prod").checkForServer())
        .doesNotThrowAnyException();
    for (var version : List.of("0", "-1", "one", "1.5")) {
      assertThatThrownBy(() -> with(Settings.LINK_KEY_VERSION, version, "prod").checkForServer())
          .hasMessageContaining(Settings.LINK_KEY_VERSION + " must be a number");
    }
  }

  /** Production never holds the key itself, however long it is. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "dev-only-authenticator-key",
        "invented-value-for-this-test-0123456789",
        "AWS-KMS"
      })
  void refusesAnAuthenticatorKeyOfItsOwnInProductionWithoutRepeatingIt(String key) {
    assertThatThrownBy(() -> with(Settings.AUTHENTICATOR_KEY, key, "prod").checkForServer())
        .hasMessageContaining(Settings.AUTHENTICATOR_KEY + " must be aws-kms")
        .hasMessageNotContaining(key);
    assertThatCode(() -> with(Settings.AUTHENTICATOR_KEY, key, "dev").checkForServer())
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        Settings.STAFF_ORIGIN,
        Settings.DB_URL,
        Settings.MIGRATION_DB_USER,
        Settings.MIGRATION_DB_PASSWORD
      })
  void namesASettingMissingForTheAccountCommand(String name) {
    assertThatThrownBy(() -> with(name, null, "prod").checkForAccount())
        .hasMessageContaining(name + " is missing");
  }

  @ParameterizedTest
  @ValueSource(strings = {Settings.MIGRATION_DB_USER, Settings.MIGRATION_DB_PASSWORD})
  void namesASettingMissingForTheMigration(String name) {
    assertThatThrownBy(() -> with(name, null, "prod").checkForMigration())
        .hasMessageContaining(name + " is missing");
    assertThatCode(() -> with(name, null, "prod").checkForServer()).doesNotThrowAnyException();
  }

  /** The server neither has them nor misses them. */
  @ParameterizedTest
  @ValueSource(
      strings = {Settings.DB_URL, Settings.DISPOSAL_DB_USER, Settings.DISPOSAL_DB_PASSWORD})
  void namesASettingMissingForTheDeletion(String name) {
    assertThatThrownBy(() -> with(name, null, "prod").checkForDisposal())
        .hasMessageContaining(name + " is missing");
    if (!name.equals(Settings.DB_URL)) {
      assertThatCode(() -> with(name, null, "prod").checkForServer()).doesNotThrowAnyException();
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://app.filesacross.com",
        "https://app.filesacross.com/",
        "https://app.filesacross.com:8443",
        "https://app.localhost",
        "https://localhost",
        "https://127.0.0.1",
        "https://[::1]",
        "https://app.example.com",
        "https://app.filesacross.test",
        "https://app.localhost.",
        "https://app.filesacross.com.",
        "https://APP.filesacross.com",
        "https://app.Localhost"
      })
  void refusesATestAddressWithoutRepeatingIt(String address) {
    assertThatThrownBy(() -> with(Settings.STAFF_ORIGIN, address, "prod").checkForServer())
        .hasMessageContaining(Settings.STAFF_ORIGIN)
        .hasMessageNotContaining(address);
  }

  @ParameterizedTest
  @ValueSource(strings = {"http://app.localhost:15173", "https://[::1]", "https://app.example.com"})
  void acceptsATestAddressWhileBuilding(String address) {
    assertThatCode(() -> with(Settings.STAFF_ORIGIN, address, "dev").checkForServer())
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "not an address",
        "app.filesacross.com",
        "https://",
        "https:///path",
        "https://under_score.filesacross.com",
        "ftp://app.filesacross.com",
        "https://app.filesacross.com/path"
      })
  void namesAMalformedAddressInEveryProfile(String address) {
    for (var profile : List.of("prod", "dev", "test")) {
      assertThatThrownBy(() -> with(Settings.VISITOR_ORIGIN, address, profile).checkForServer())
          .isInstanceOf(UnsafeSettingsException.class)
          .hasMessageContaining(Settings.VISITOR_ORIGIN + " must be a web address")
          .hasMessageNotContaining(address);
    }
  }

  @Test
  void namesAPasswordThatQuarkusWouldTryToFillIn() {
    for (var profile : List.of("prod", "dev", "test")) {
      assertThatThrownBy(() ->
              with(Settings.DB_PASSWORD, "invented-${value}-for-this-test", profile)
                  .checkForServer())
          .hasMessageContaining(Settings.DB_PASSWORD + " must not contain ${")
          .hasMessageNotContaining("invented");
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"filesacross_migrator", "postgres", "FILESACROSS_APP", "filesacross_app "})
  void theServerRunsOnlyWithTheRoleOfTheApplication(String user) {
    assertThatThrownBy(() -> with(Settings.DB_USER, user, "prod").checkForServer())
        .hasMessageContaining(Settings.DB_USER + " must be filesacross_app");
    assertThatThrownBy(
            () -> with(Settings.MIGRATION_DB_USER, user + "x", "prod").checkForMigration())
        .hasMessageContaining(Settings.MIGRATION_DB_USER + " must be filesacross_migrator");
    assertThatThrownBy(() -> with(Settings.DISPOSAL_DB_USER, user, "prod").checkForDisposal())
        .hasMessageContaining(Settings.DISPOSAL_DB_USER + " must be filesacross_disposal");
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "QUARKUS_DATASOURCE_USERNAME",
        "QUARKUS_DATASOURCE_JDBC_URL",
        "QUARKUS_HTTP_HOST",
        "_PROD_QUARKUS_DATASOURCE_PASSWORD",
        "_PROD_FILESACROSS_DB_URL",
        "quarkus.datasource.password",
        "filesacross.db.user",
        "QUARKUS_CONFIG_LOCATIONS",
        "_PROD_QUARKUS_CONFIG_LOCATIONS",
        "SMALLRYE_CONFIG_LOCATIONS",
        "quarkus.config.profile.parent"
      })
  void refusesAVariableThatWouldReplaceACheckedSetting(String name) {
    assertThatThrownBy(() -> with(name, "invented", "prod").checkForServer())
        .hasMessageContaining(name + " must not be set")
        .hasMessageNotContaining("invented");
    assertThatCode(() -> with(name, "invented", "dev").checkForServer()).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "quarkus.datasource.jdbc.url",
        "quarkus.http.host",
        "%prod.quarkus.datasource.username",
        "filesacross.staff-origin",
        "filesacross.db.password",
        "quarkus.config.locations",
        "smallrye.config.locations"
      })
  void refusesAJavaPropertyThatWouldReplaceACheckedSetting(String name) {
    assertThatThrownBy(() -> new Settings(GOOD, Set.of(name), List.of(), "prod").checkForServer())
        .hasMessageContaining("-D" + name + " must not be set");
    assertThatCode(
            () -> new Settings(inDevelopment(), Set.of(name), List.of(), "test").checkForServer())
        .doesNotThrowAnyException();
  }

  @Test
  void refusesAFileThatCouldReplaceACheckedSetting(@TempDir Path folder) throws IOException {
    Files.createDirectory(folder.resolve("config"));
    for (var name : List.of(".env", "config/application-prod.properties", "config/other.txt")) {
      Files.writeString(folder.resolve(name), "invented");
    }
    var files = Settings.filesIn(folder);

    assertThatThrownBy(() -> new Settings(GOOD, Set.of(), files, "prod").checkForServer())
        .hasMessageContaining(".env must not exist")
        .hasMessageContaining("config/application-prod.properties must not exist")
        .hasMessageNotContaining("other.txt");
    assertThatCode(() -> new Settings(inDevelopment(), Set.of(), files, "dev").checkForServer())
        .doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(strings = {" ", "development", "1.0.0", "1.0.0-0123456", "1.0-latest"})
  void theVersionMustBeKnownInProduction(String version) {
    assertThatThrownBy(() -> with(Settings.VERSION, version, "prod").checkForServer())
        .hasMessageContaining(Settings.VERSION);
    assertThatCode(() -> with(Settings.VERSION, version, "dev").checkForServer())
        .doesNotThrowAnyException();
  }

  @Test
  void leavesOtherNamesAlone() {
    var values = new HashMap<>(GOOD);
    values.put("FILESACROSS_HTTP_PORT", "18080");
    values.put("QUARKUS_LOG_LEVEL", "INFO");

    assertThatCode(() ->
            new Settings(values, Set.of("java.home", "user.name"), List.of(), "prod")
                .checkForServer())
        .doesNotThrowAnyException();
  }

  @Test
  void refusesOneAddressForBothApps() {
    assertThatThrownBy(() ->
            with(Settings.VISITOR_ORIGIN, GOOD.get(Settings.STAFF_ORIGIN), "prod").checkForServer())
        .hasMessageContaining(Settings.VISITOR_ORIGIN + " must differ");
  }

  @ParameterizedTest
  @ValueSource(strings = {"dev-only-app-password", "dev-only-a-much-longer-password", "tiny-one"})
  void refusesADevelopmentOrShortPasswordWithoutRepeatingIt(String password) {
    assertThatThrownBy(() -> with(Settings.DB_PASSWORD, password, "prod").checkForServer())
        .hasMessageContaining(Settings.DB_PASSWORD)
        .hasMessageNotContaining(password);
    assertThatThrownBy(
            () -> with(Settings.MIGRATION_DB_PASSWORD, password, "prod").checkForMigration())
        .hasMessageContaining(Settings.MIGRATION_DB_PASSWORD);
    assertThatThrownBy(
            () -> with(Settings.DISPOSAL_DB_PASSWORD, password, "prod").checkForDisposal())
        .hasMessageContaining(Settings.DISPOSAL_DB_PASSWORD)
        .hasMessageNotContaining(password);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "jdbc:postgresql://127.0.0.1:24329/filesacross",
        "jdbc:postgresql://localhost:24330/filesacross?ssl=true",
        "postgres://somewhere/filesacross"
      })
  void refusesADevelopmentDatabase(String url) {
    assertThatThrownBy(() -> with(Settings.DB_URL, url, "prod").checkForServer())
        .hasMessageContaining(Settings.DB_URL)
        .hasMessageNotContaining(url);
  }

  @Test
  void treatsAnUnknownProfileAsProduction() {
    assertThatThrownBy(() -> with(Settings.DB_PASSWORD, "short", "dev,prod").checkForServer())
        .isInstanceOf(UnsafeSettingsException.class);
  }

  @Test
  void namesAllProblemsAtOnce() {
    assertThatThrownBy(() -> new Settings(Map.of(), Set.of(), List.of(), "prod").checkForServer())
        .hasMessageContainingAll(
            Settings.STAFF_ORIGIN,
            Settings.VISITOR_ORIGIN,
            Settings.DB_URL,
            Settings.DB_USER,
            Settings.DB_PASSWORD);
  }

  /** Development can never send, however it is started, and production always really sends. */
  @Test
  void onlyProductionSendsEmailsAndItNeverRecordsThem() {
    assertThatThrownBy(() -> with(Settings.EMAIL, "/tmp/emails", "prod").checkForServer())
        .hasMessageContaining(Settings.EMAIL + " must be aws-ses")
        .hasMessageNotContaining("/tmp/emails");
    for (var profile : List.of("dev", "test")) {
      assertThatThrownBy(() -> with(Settings.EMAIL, "aws-ses", profile).checkForServer())
          .hasMessageContaining("development can never send an email");
      assertThatThrownBy(() -> Settings.sendsEmail("aws-ses", profile))
          .isInstanceOf(UnsafeSettingsException.class);
      assertThat(Settings.sendsEmail("/tmp/emails", profile)).isFalse();
    }
    for (var profile : List.of("prod", "dev,prod", "other")) {
      assertThatThrownBy(() -> Settings.sendsEmail("/tmp/emails", profile))
          .isInstanceOf(UnsafeSettingsException.class);
      assertThat(Settings.sendsEmail("aws-ses", profile)).isTrue();
    }
  }

  /** Signed forms of real people never lie on the disk of a server, nor invented ones at AWS. */
  @Test
  void onlyProductionKeepsFilesAtAws() {
    assertThatThrownBy(() -> with(Settings.FILES, "/tmp/files", "prod").checkForServer())
        .hasMessageContaining(Settings.FILES + " must be aws-s3")
        .hasMessageNotContaining("/tmp/files");
    for (var profile : List.of("dev", "test")) {
      assertThatThrownBy(() -> with(Settings.FILES, "aws-s3", profile).checkForServer())
          .hasMessageContaining("development can never reach the files of production");
      assertThatThrownBy(() -> Settings.keepsFilesAtAws("aws-s3", profile))
          .isInstanceOf(UnsafeSettingsException.class);
      assertThat(Settings.keepsFilesAtAws("/tmp/files", profile)).isFalse();
    }
    for (var profile : List.of("prod", "dev,prod", "other")) {
      assertThatThrownBy(() -> Settings.keepsFilesAtAws("/tmp/files", profile))
          .isInstanceOf(UnsafeSettingsException.class);
      assertThat(Settings.keepsFilesAtAws("aws-s3", profile)).isTrue();
    }
  }

  @Test
  void theSendingAddressIsOursInEveryProfile() {
    for (var profile : List.of("prod", "dev", "test")) {
      assertThatThrownBy(
              () -> with(Settings.SENDING_ADDRESS, "a@evil.example", profile).checkForServer())
          .hasMessageContaining(Settings.SENDING_ADDRESS + " must be an address at filesacross.com")
          .hasMessageNotContaining("evil");
    }
  }

  /** Every link in an email goes to these addresses (AD-9). */
  @ParameterizedTest
  @ValueSource(strings = {"https://app.other-company.com", "https://evilfilesacross.com"})
  void productionRunsOnlyAtOurOwnAddresses(String address) {
    for (var name : List.of(Settings.STAFF_ORIGIN, Settings.VISITOR_ORIGIN)) {
      assertThatThrownBy(() -> with(name, address, "prod").checkForServer())
          .hasMessageContaining(name + " must be at filesacross.com")
          .hasMessageNotContaining(address);
    }
  }

  private static HashMap<String, String> inDevelopment() {
    var values = new HashMap<>(GOOD);
    values.put(Settings.EMAIL, "/invented/emails");
    values.put(Settings.FILES, "/invented/files");
    return values;
  }

  private static Settings with(String name, String value, String profile) {
    var values = Set.of("dev", "test").contains(profile) ? inDevelopment() : new HashMap<>(GOOD);
    if (value == null) {
      values.remove(name);
    } else {
      values.put(name, value);
    }
    return new Settings(values, Set.of(), List.of(), profile);
  }

  /** D-94: production starts without it, and then nobody can send files. */
  @Test
  void withoutTheUploadSettingNobodyCanUpload() {
    for (var value : new String[] {null, ""}) {
      for (var profile : List.of("prod", "dev", "test")) {
        assertThatCode(() -> with(Settings.UPLOADS, value, profile).checkForServer())
            .doesNotThrowAnyException();
      }
    }
    assertThat(Settings.uploads("", "prod")).isEqualTo(Settings.Uploads.OFF_IN_PRODUCTION);
    assertThat(Settings.uploads("", "prod,extra")).isEqualTo(Settings.Uploads.OFF_IN_PRODUCTION);
    assertThat(Settings.uploads("", "dev")).isEqualTo(Settings.Uploads.OFF);
    assertThat(Settings.uploads("aws-s3", "prod")).isEqualTo(Settings.Uploads.AWS);
    for (var address : List.of("http://127.0.0.1:24332/incoming", "https://127.0.0.1:1/a-b")) {
      assertThat(Settings.uploads(address, "test")).isEqualTo(Settings.Uploads.LOCAL);
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://127.0.0.1:24332/incoming",
        "https://store.example/incoming",
        "aws",
        " ",
        "aws-s3 ",
        "AWS-S3"
      })
  void productionSendsFilesNowhereElse(String value) {
    assertThatThrownBy(() -> with(Settings.UPLOADS, value, "prod").checkForServer())
        .isInstanceOf(UnsafeSettingsException.class)
        .hasMessageContaining(Settings.UPLOADS + " must be empty or aws-s3");
    assertThatThrownBy(() -> Settings.uploads(value, "prod"))
        .isInstanceOf(UnsafeSettingsException.class);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "aws-s3",
        "https://store.example/incoming",
        "http://127.0.0.1/incoming",
        "http://127.0.0.1:1/",
        "http://127.0.0.1:1/a/b",
        "http://127.0.0.1:1@store.example/incoming",
        "http://127.0.0.1:1/incoming?a=b"
      })
  void developmentSendsFilesOnlyToThisComputer(String value) {
    for (var profile : List.of("dev", "test")) {
      assertThatThrownBy(() -> with(Settings.UPLOADS, value, profile).checkForServer())
          .isInstanceOf(UnsafeSettingsException.class)
          .hasMessageContaining(Settings.UPLOADS + " must be empty or a store on this computer");
    }
  }

  /** Until whoever gets such an email is told what happens with their details. */
  @ParameterizedTest
  @ValueSource(strings = {"true", "TRUE", "yes", "1", " ", "on"})
  void productionDoesNotStartWhileFormsCanBeEmailed(String value) {
    assertThatThrownBy(() -> with(Settings.FORM_BY_EMAIL, value, "prod").checkForServer())
        .isInstanceOf(UnsafeSettingsException.class)
        .hasMessageContaining(Settings.FORM_BY_EMAIL + " must be empty");
    for (var profile : List.of("prod", "prod,extra", "dev,prod")) {
      assertThatThrownBy(() -> Settings.emailsForms(value, profile))
          .isInstanceOf(UnsafeSettingsException.class);
    }
  }

  @Test
  void formsAreOnlyEmailedWhereSomebodySaysSo() {
    for (var value : new String[] {null, "", "false"}) {
      for (var profile : List.of("prod", "dev", "test")) {
        assertThatCode(() -> with(Settings.FORM_BY_EMAIL, value, profile).checkForServer())
            .doesNotThrowAnyException();
        assertThat(Settings.emailsForms(value == null ? "" : value, profile)).isFalse();
      }
    }
    for (var profile : List.of("dev", "test")) {
      assertThatCode(() -> with(Settings.FORM_BY_EMAIL, "true", profile).checkForServer())
          .doesNotThrowAnyException();
      assertThat(Settings.emailsForms("true", profile)).isTrue();
      assertThatThrownBy(() -> with(Settings.FORM_BY_EMAIL, "yes", profile).checkForServer())
          .hasMessageContaining(Settings.FORM_BY_EMAIL + " must be true, false or empty");
    }
  }

  /** Until a lawyer has read what stands on the paper (T-19). */
  @ParameterizedTest
  @ValueSource(strings = {"true", "TRUE", "yes", "1", " ", "on"})
  void productionDoesNotStartWithFormsOnPaper(String value) {
    assertThatThrownBy(() -> with(Settings.PAPER_FORM, value, "prod").checkForServer())
        .isInstanceOf(UnsafeSettingsException.class)
        .hasMessageContaining(Settings.PAPER_FORM + " must be empty");
    for (var profile : List.of("prod", "prod,extra", "dev,prod")) {
      assertThatThrownBy(() -> Settings.takesPaperForms(value, profile))
          .isInstanceOf(UnsafeSettingsException.class);
    }
  }

  @Test
  void formsAreOnlySignedOnPaperWhereSomebodySaysSo() {
    for (var value : new String[] {null, "", "false"}) {
      for (var profile : List.of("prod", "dev", "test")) {
        assertThatCode(() -> with(Settings.PAPER_FORM, value, profile).checkForServer())
            .doesNotThrowAnyException();
        assertThat(Settings.takesPaperForms(value == null ? "" : value, profile)).isFalse();
      }
    }
    for (var profile : List.of("dev", "test")) {
      assertThatCode(() -> with(Settings.PAPER_FORM, "true", profile).checkForServer())
          .doesNotThrowAnyException();
      assertThat(Settings.takesPaperForms("true", profile)).isTrue();
    }
  }

  /** CLOSED: no line in the settings of the server opens a page there. */
  @ParameterizedTest
  @ValueSource(strings = {"open", "OPEN", "true", "yes", "1", " ", "closed"})
  void productionDoesNotStartWithPublicPages(String value) {
    assertThatThrownBy(() -> with(Settings.PUBLIC_PAGES, value, "prod").checkForServer())
        .isInstanceOf(UnsafeSettingsException.class)
        .hasMessageContaining(Settings.PUBLIC_PAGES + " must be empty")
        .hasMessageContaining("privacy notice");
    for (var profile : List.of("prod", "prod,extra", "dev,prod")) {
      assertThatThrownBy(() -> Settings.opensPublicPages(value, profile))
          .isInstanceOf(UnsafeSettingsException.class);
      // The one that says it to the rest of the server.
      assertThatThrownBy(() -> new PublicPagesOfServer(value, profile))
          .isInstanceOf(UnsafeSettingsException.class);
    }
  }

  @Test
  void publicPagesAreOnlyOpenWhereSomebodySaysSo() {
    for (var value : new String[] {null, ""}) {
      for (var profile : List.of("prod", "dev", "test")) {
        assertThatCode(() -> with(Settings.PUBLIC_PAGES, value, profile).checkForServer())
            .doesNotThrowAnyException();
        assertThat(Settings.opensPublicPages("", profile)).isFalse();
        assertThat(new PublicPagesOfServer("", profile).isOpen()).isFalse();
      }
    }
    for (var profile : List.of("dev", "test")) {
      assertThatCode(() -> with(Settings.PUBLIC_PAGES, "open", profile).checkForServer())
          .doesNotThrowAnyException();
      assertThat(Settings.opensPublicPages("open", profile)).isTrue();
      assertThat(new PublicPagesOfServer("open", profile).isOpen()).isTrue();
      assertThatThrownBy(() -> with(Settings.PUBLIC_PAGES, "true", profile).checkForServer())
          .hasMessageContaining(Settings.PUBLIC_PAGES + " must be open or empty");
    }
  }
}
