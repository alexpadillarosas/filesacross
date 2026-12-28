package com.filesacross.core.access;

import com.filesacross.core.signin.SecretToken;
import java.net.InetAddress;

/**
 * Whoever types a code for a link, as far as wrong ones are counted: a browser, and the network
 * that it is in. {@link LinkTries} knows them only as hashes.
 *
 * @param browser the lasting token of the browser. It opens nothing
 */
public record LinkVisitor(String browser, InetAddress address) {

  byte[] browserHash() {
    return SecretToken.hash(browser);
  }

  /** Never the token. */
  @Override
  public String toString() {
    return "LinkVisitor";
  }
}
