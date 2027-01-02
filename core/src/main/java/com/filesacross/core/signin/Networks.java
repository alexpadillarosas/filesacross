package com.filesacross.core.signin;

import java.net.InetAddress;
import java.util.Arrays;
import java.util.Optional;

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

  /**
   * Its first 48 bits for IPv6, because one customer can have all the networks that begin with
   * them. Nothing for IPv4, where neighbours have nothing to do with each other.
   */
  public static Optional<String> wide(InetAddress address) {
    var bytes = address.getAddress();
    return bytes.length == 16
        ? Optional.of(Arrays.toString(Arrays.copyOf(bytes, 6)))
        : Optional.empty();
  }
}
