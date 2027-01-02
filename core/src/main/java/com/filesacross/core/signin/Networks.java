package com.filesacross.core.signin;

import java.net.InetAddress;
import java.util.Arrays;

/** What counts as one address when visitors are counted. */
public final class Networks {

  private Networks() {}

  /** As below, for a hash. */
  public static byte[] bytesOf(InetAddress address) {
    var bytes = address.getAddress();
    return bytes.length == 16 ? Arrays.copyOf(bytes, 8) : bytes;
  }

  /** One IPv6 connection has a whole network of addresses, so only its first half counts. */
  public static String of(InetAddress address) {
    return Arrays.toString(bytesOf(address));
  }
}
