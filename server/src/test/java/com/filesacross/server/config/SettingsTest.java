package com.filesacross.server.config;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Q-29 for the server. */
class SettingsTest {

  private static final Map<String, String> GOOD =
      Map.of(
          Settings.STAFF_ORIGIN, "https://app.filesacross.com",
          Settings.VISITOR_ORIGIN, "https://secure.filesacross.com",
          Settings.DB_URL, "jdbc:postgresql://127.0.0.1:5432/filesacross",
          Settings.DB_USER, "filesacross_app",
          Settings.DB_PASSWORD, "invented-value-for-this-test",
          Settings.MIGRATION_DB_USER, "filesacross_migrator",
          Settings.MIGRATION_DB_PASSWORD, "invented-value-for-this-test");

  @Test
  void acceptsCompleteProductionSettings() {
    var settings = new Settings(GOOD, "prod");

    assertThatCode(settings::checkForServer).doesNotThrowAnyException();
    assertThatCode(settings::checkForMigration).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        Settings.STAFF_ORIGIN,
        Settings.VISITOR_ORIGIN,
        Settings.DB_URL,
        Settings.DB_USER,
        Settings.DB_PASSWORD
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

  @ParameterizedTest
  @ValueSource(strings = {Settings.MIGRATION_DB_USER, Settings.MIGRATION_DB_PASSWORD})
  void namesASettingMissingForTheMigration(String name) {
    assertThatThrownBy(() -> with(name, null, "prod").checkForMigration())
        .hasMessageContaining(name + " is missing");
    assertThatCode(() -> with(name, null, "prod").checkForServer()).doesNotThrowAnyException();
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
        "not an address"
      })
  void refusesATestAddressWithoutRepeatingIt(String address) {
    assertThatThrownBy(() -> with(Settings.STAFF_ORIGIN, address, "prod").checkForServer())
        .hasMessageContaining(Settings.STAFF_ORIGIN)
        .hasMessageNotContaining(address);
    assertThatCode(() -> with(Settings.STAFF_ORIGIN, address, "dev").checkForServer())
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
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "jdbc:postgresql://127.0.0.1:54329/filesacross",
        "jdbc:postgresql://localhost:54330/filesacross?ssl=true",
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
    assertThatThrownBy(() -> new Settings(Map.of(), "prod").checkForServer())
        .hasMessageContainingAll(
            Settings.STAFF_ORIGIN,
            Settings.VISITOR_ORIGIN,
            Settings.DB_URL,
            Settings.DB_USER,
            Settings.DB_PASSWORD);
  }

  private static Settings with(String name, String value, String profile) {
    var values = new HashMap<>(GOOD);
    if (value == null) {
      values.remove(name);
    } else {
      values.put(name, value);
    }
    return new Settings(values, profile);
  }
}
