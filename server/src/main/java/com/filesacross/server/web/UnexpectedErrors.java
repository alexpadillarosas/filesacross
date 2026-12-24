package com.filesacross.server.web;

import jakarta.enterprise.context.ApplicationScoped;
import org.jboss.logging.Logger;

/**
 * Logs what went wrong and where, but not the error's own message: messages often repeat what a
 * person typed or a value from the database (AD-16).
 */
@ApplicationScoped
class UnexpectedErrors {

  private static final Logger LOG = Logger.getLogger(UnexpectedErrors.class);

  void record(Throwable error) {
    LOG.error("Unexpected error", new WithoutMessage(error, 0));
  }

  /** For a failure that came without an error. */
  void record(int status) {
    LOG.error("Unexpected failure with status " + status);
  }

  private static final class WithoutMessage extends RuntimeException {

    private static final long serialVersionUID = 1L;
    private static final int DEEPEST_CAUSE = 10;

    WithoutMessage(Throwable original, int depth) {
      super(
          original.getClass().getName(),
          original.getCause() == null || depth == DEEPEST_CAUSE
              ? null
              : new WithoutMessage(original.getCause(), depth + 1));
      setStackTrace(original.getStackTrace());
    }
  }
}
