package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;

/**
 * The program was never reached, or never read the question, so it did nothing. With every other
 * failure it may have.
 */
class HelperMissingException extends TemporarilyUnavailableException {

  private static final long serialVersionUID = 1L;

  HelperMissingException(String what, Throwable cause) {
    super(what, cause);
  }
}
