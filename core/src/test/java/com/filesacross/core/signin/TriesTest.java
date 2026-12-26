package com.filesacross.core.signin;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;

class TriesTest {

  @Test
  void anIpv6NetworkCountsAsOneVisitorAndAnIpv4AddressToo() throws Exception {
    assertThat(key("2001:db8:1:2::1")).isEqualTo(key("2001:db8:1:2:ffff::9"));
    assertThat(key("2001:db8:1:2::1")).isNotEqualTo(key("2001:db8:1:3::1"));
    assertThat(key("192.0.2.1")).isNotEqualTo(key("192.0.2.2"));
  }

  private static byte[] key(String address) throws Exception {
    return Tries.keyOf(InetAddress.getByName(address));
  }
}
