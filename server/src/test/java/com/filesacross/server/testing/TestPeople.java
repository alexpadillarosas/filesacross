package com.filesacross.server.testing;

import com.filesacross.core.files.UploadOwner;
import com.filesacross.core.files.Wanted;
import jakarta.inject.Singleton;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

/**
 * Says whom the files of {@link ArrivedFiles} must be about, because those belong to no Delivery.
 * About every other one, only the real module says something.
 */
@Singleton
public class TestPeople implements UploadOwner {

  public static final Wanted ZEBEDEE =
      new Wanted("Zebedee Quillfeather", null, LocalDate.of(1984, 3, 9));

  @Override
  public Optional<Wanted> wanted(Connection connection, UUID subject) throws SQLException {
    try (var question =
        connection.prepareStatement("SELECT 1 FROM transfers.delivery WHERE id = ?")) {
      question.setObject(1, subject);
      try (var answer = question.executeQuery()) {
        return answer.next() ? Optional.empty() : Optional.of(ZEBEDEE);
      }
    }
  }

  @Override
  public void gaveUp(Connection connection, UUID subject, int files) {
    // Nobody hears of it.
  }
}
