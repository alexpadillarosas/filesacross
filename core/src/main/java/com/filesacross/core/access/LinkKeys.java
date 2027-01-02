package com.filesacross.core.access;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.signin.Networks;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * The secret keys that make the token of an Upload Link out of the ID of its grant, and the hashes
 * of emailed codes. They stand in no database, so whoever reads one can't make a link, and can't
 * try all codes against a hash. The server can make the same link again whenever it sends it. What
 * a key is used for stands at the beginning of its input, so that no use can stand for another one.
 */
public final class LinkKeys {

  /** For 256 random bits out of letters and digits. */
  public static final int SHORTEST = 43;

  private static final String ALGORITHM = "HmacSHA256";

  private final int current;
  private final Map<Integer, String> keys;

  /**
   * @param version of the key for new links. The next key has the next number
   * @param key for new links
   * @param before the key with the number before, or null. Links that were sent work without it.
   *     But an email that still waits, and each reminder with such a link, needs it as long as the
   *     link is open
   */
  public LinkKeys(int version, String key, String before) {
    if (version < 1 || key == null || key.isBlank()) {
      throw new IllegalArgumentException("There is no key for Upload Links");
    }
    this.current = version;
    this.keys =
        before == null || before.isBlank()
            ? Map.of(version, key)
            : Map.of(version, key, version - 1, before);
  }

  int current() {
    return current;
  }

  boolean has(int version) {
    return keys.containsKey(version);
  }

  /**
   * The same each time.
   *
   * @throws TemporarilyUnavailableException when this server doesn't have that key
   */
  String token(UUID grant, int version) {
    var key = keys.get(version);
    if (key == null) {
      throw new TemporarilyUnavailableException("The key for this Upload Link isn't here");
    }
    return Base64.getUrlEncoder().withoutPadding().encodeToString(sign(key, "upload " + grant));
  }

  /**
   * The hash of a code, which only this server can make.
   *
   * @param what the code is good for
   * @param code its own ID, so that the same digits have another hash each time
   * @return nothing when this server doesn't have that key any more
   */
  Optional<byte[]> hashOfCode(String what, UUID code, String digits, int version) {
    return Optional.ofNullable(keys.get(version))
        .map(key -> sign(key, "code " + what + " " + code + " " + digits));
  }

  /**
   * Stands for the network that a visitor comes from. Nobody can find it out by trying all of them.
   */
  byte[] hashOfNetwork(InetAddress address) {
    return sign(keys.get(current), "network " + Networks.of(address));
  }

  /**
   * The same for the searches from public pages. It is another hash, so nobody can tell from both
   * that it is the same network.
   */
  public byte[] hashOfSearchingNetwork(InetAddress address) {
    return sign(keys.get(current), "searching network " + Networks.of(address));
  }

  /** The same for the wide network around it. Nothing for IPv4, which has none. */
  public Optional<byte[]> hashOfSearchingWideNetwork(InetAddress address) {
    return Networks.wide(address)
        .map(network -> sign(keys.get(current), "searching wide network " + network));
  }

  /**
   * Stands for a browser that searches from a public page.
   *
   * @param visit its visit of that page
   */
  public byte[] hashOfSearchingVisit(UUID visit) {
    return sign(keys.get(current), "searching visit " + visit);
  }

  /**
   * Stands for the calls that Staff see on the page of a Request. The page gives it back, and
   * nobody can find out from it what the calls are about. With the next key, a page that is open
   * says that something changed, and is right again once it is loaded.
   *
   * @param request whose calls they are
   * @param calls in our own words, without a name or a number
   */
  public byte[] hashOfWaitingCalls(UUID request, String calls) {
    return sign(keys.get(current), "waiting calls " + request + " " + calls);
  }

  /**
   * Stands for an email address, for something that must be known of it for a long time. As above,
   * nobody can find it out by trying addresses.
   *
   * @param address in the one way in which it is always written
   * @return with each key that this server has, the one for new ones first
   */
  public List<byte[]> hashesOfAddress(String address) {
    return withAll("address " + address);
  }

  /**
   * The hash of a code for the form on a public page, as above.
   *
   * @return nothing when this server doesn't have that key any more
   */
  public Optional<byte[]> hashOfPageCode(UUID code, String digits, int version) {
    return Optional.ofNullable(keys.get(version))
        .map(key -> sign(key, "page code " + code + " " + digits));
  }

  /** The version of the key for new codes. */
  public int versionForPageCodes() {
    return current;
  }

  /**
   * Stands for an address that gets such codes. It is another hash than the one above, so nobody
   * can tell from both that it is the same address.
   *
   * @param address in the one way in which it is always written
   * @return with each key that this server has, the one for new ones first
   */
  public List<byte[]> hashesOfPageAddress(String address) {
    return withAll("page address " + address);
  }

  /**
   * Stands for a browser that asks for such codes or types them, by its visit of the page. With
   * each key, as above, so that another key ends no count. So do the next three.
   */
  public List<byte[]> hashesOfPageVisit(UUID visit) {
    return withAll("page visit " + visit);
  }

  /** The same for the network that it is in. */
  public List<byte[]> hashesOfPageNetwork(InetAddress address) {
    return withAll("page network " + Networks.of(address));
  }

  /** The same for the wide network around it. Nothing for IPv4, which has none. */
  public Optional<List<byte[]>> hashesOfPageWideNetwork(InetAddress address) {
    return Networks.wide(address).map(network -> withAll("page wide network " + network));
  }

  /** The same for the page, because the counts belong to no practice. */
  public List<byte[]> hashesOfPage(UUID page) {
    return withAll("page " + page);
  }

  /** The newest key first. */
  private List<byte[]> withAll(String text) {
    return keys.entrySet().stream()
        .sorted(Map.Entry.<Integer, String>comparingByKey().reversed())
        .map(one -> sign(one.getValue(), text))
        .toList();
  }

  private static byte[] sign(String key, String text) {
    try {
      var mac = Mac.getInstance(ALGORITHM);
      mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8), ALGORITHM));
      return mac.doFinal(text.getBytes(StandardCharsets.US_ASCII));
    } catch (NoSuchAlgorithmException | InvalidKeyException e) {
      throw new IllegalStateException(e); // every Java has it, and accepts every such key
    }
  }

  /** Never the keys. */
  @Override
  public String toString() {
    return "LinkKeys " + keys.keySet();
  }
}
