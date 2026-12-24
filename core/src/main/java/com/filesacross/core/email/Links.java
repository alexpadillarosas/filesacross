package com.filesacross.core.email;

/**
 * The only place that makes links for emails. In production they lead to filesacross.com or one of
 * its subdomains, because the server starts only with such addresses.
 *
 * @param staffOrigin the address of the staff app, without a path
 */
public record Links(String staffOrigin) {

  /** The token stands after "#", so browsers send it to no server and no log can hold it. */
  public String toJoin(String token) {
    return staffOrigin + "/join#" + token;
  }

  /** For somebody whose sign-in was reset. */
  public String toSetUpAgain(String token) {
    return staffOrigin + "/reset#" + token;
  }
}
