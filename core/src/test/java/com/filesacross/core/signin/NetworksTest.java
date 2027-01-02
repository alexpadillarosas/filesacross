package com.filesacross.core.signin;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;

class NetworksTest {

  private static InetAddress at(String address) throws UnknownHostException {
    return InetAddress.getByName(address);
  }

  @Test
  void aWideNetworkOfIPv6HasTheSameFirst48Bits() throws UnknownHostException {
    var one = Networks.wide(at("2001:db8:1:1::1"));
    assertThat(one).isPresent().isEqualTo(Networks.wide(at("2001:db8:1:ffff::1")));
    assertThat(one).isNotEqualTo(Networks.wide(at("2001:db8:2:1::1")));
    // Each of them is a network of its own all the same.
    assertThat(Networks.of(at("2001:db8:1:1::1")))
        .isEqualTo(Networks.of(at("2001:db8:1:1:ffff::1")))
        .isNotEqualTo(Networks.of(at("2001:db8:1:ffff::1")));
  }

  @Test
  void anAddressOfIPv4HasNone() throws UnknownHostException {
    assertThat(Networks.wide(at("192.0.2.1"))).isEmpty();
    // The same address, written as one of IPv6.
    assertThat(Networks.wide(at("::ffff:192.0.2.1"))).isEmpty();
  }
}
