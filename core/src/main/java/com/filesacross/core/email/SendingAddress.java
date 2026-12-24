package com.filesacross.core.email;

import java.util.regex.Pattern;

/** The one address that every email comes from: a setting of the platform (AD-9). */
public record SendingAddress(String value) {

  private static final Pattern OURS =
      Pattern.compile("[a-z0-9]+([.-][a-z0-9]+)*@filesacross\\.com");

  public SendingAddress {
    if (!isOurs(value)) {
      throw new IllegalArgumentException("Emails come only from an address at filesacross.com");
    }
  }

  public static boolean isOurs(String address) {
    return OURS.matcher(address).matches();
  }
}
