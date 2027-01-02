package com.filesacross.transfers.requests;

import com.filesacross.core.files.FileVault;
import com.filesacross.core.files.FileVault.KeptFile;
import com.filesacross.core.history.Actor;
import com.filesacross.core.history.History;
import com.filesacross.core.history.HistoryEvent;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;

/**
 * How everybody reads a Signed Form, whoever it is: {@link #find} in one transaction, {@link #read}
 * outside of any, because it can be slow, and {@link #note} in another one, which asks again
 * whether whoever wants it may have it. The file is compared with what was signed before anybody
 * gets anything of it.
 */
final class StoredForms {

  private final FileVault files;
  private final History history;

  StoredForms(FileVault files, History history) {
    this.files = files;
    this.history = history;
  }

  /**
   * Nothing while the file is known to be another one. Then the store isn't asked each time.
   *
   * @param id of a file that is kept
   */
  Optional<KeptFile> find(Connection connection, UUID id) throws SQLException {
    var file = FileVault.find(connection, id).orElseThrow();
    return files.mayRead(connection, file) ? Optional.of(file) : Optional.empty();
  }

  /**
   * Nothing when it isn't what was signed.
   *
   * @throws com.filesacross.core.TemporarilyUnavailableException when nobody knows
   */
  Optional<byte[]> read(KeptFile file) {
    return files.read(file);
  }

  /**
   * What came of it. The Super Admin and the people of the practice hear once that it changed.
   *
   * @param actor who wanted it
   * @param subject the SigningPack, or the Request of a form on paper
   */
  void note(Connection connection, Actor actor, UUID subject, KeptFile file, boolean fits)
      throws SQLException {
    if (fits) {
      files.noteFits(connection, file);
    } else if (files.noteChanged(connection, file)) {
      history.record(connection, HistoryEvent.SIGNED_FORM_CHANGED, actor, subject);
    }
  }
}
