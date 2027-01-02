package com.filesacross.transfers.requests;

import com.filesacross.core.files.IncomingFiles;
import com.filesacross.core.files.RefusedFiles;
import com.filesacross.core.files.UploadOwner;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.UUID;

/**
 * Gives up the scan of a form that nobody can confirm any more. It belongs to its Request, and ends
 * as soon as that waits for no signature. {@link RequestLifecycle} calls this with each such
 * change, so {@link PaperUploads} needn't know who made it.
 */
@ApplicationScoped
public class PaperScans implements UploadOwner {

  private final IncomingFiles files;

  public PaperScans(IncomingFiles files) {
    this.files = files;
  }

  /** The Request is held, and it is safe to repeat. */
  void end(Connection connection, UUID request) throws SQLException {
    files.endAll(connection, request);
    // After the file, so that nothing that the scanner says meanwhile stays behind.
    RefusedFiles.forget(connection, request);
  }

  /** The page says it, and nobody is told anything else: the paper is still there. */
  @Override
  public void gaveUp(Connection connection, UUID subject, int files) {}
}
