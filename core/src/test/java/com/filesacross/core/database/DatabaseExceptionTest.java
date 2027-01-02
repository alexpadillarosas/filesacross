package com.filesacross.core.database;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.SQLException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class DatabaseExceptionTest {

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", "08001", "08006", "28P01", "53300", "57P01", "58030"})
  void theDatabaseCannotBeUsed(String state) {
    assertThat(new DatabaseException(new SQLException("x", state)).isUnavailable()).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"23505", "40P01", "42501", "42P01"})
  void theDatabaseRefusedWhatWeAsked(String state) {
    assertThat(new DatabaseException(new SQLException("x", state)).isUnavailable()).isFalse();
  }
}
