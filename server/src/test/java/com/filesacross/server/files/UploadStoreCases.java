package com.filesacross.server.files;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.UploadStore;
import com.filesacross.core.files.UploadStore.StoredPart;
import com.filesacross.server.testing.TestUploads;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * What every store of incoming files must do. It runs against the one of the tests and against the
 * real program with a real store, so that the two can't drift apart.
 */
abstract class UploadStoreCases {

  /** The smallest that S3 takes, except for the last one. */
  private static final byte[] FIRST = new byte[5 * 1024 * 1024];

  private static final byte[] LAST =
      "the last part".getBytes(java.nio.charset.StandardCharsets.UTF_8);

  private static final Pattern SIGNATURE = Pattern.compile("X-Amz-Signature=([^&]+)");

  static {
    Arrays.fill(FIRST, (byte) 7);
  }

  private final UUID name = UUID.randomUUID();

  abstract UploadStore store();

  /** What a browser does. Whether the store took it. */
  abstract boolean put(String address, byte[] content) throws Exception;

  /** The ID is a secret, so the log is searched for it. */
  private String started(UUID name) {
    return remember(store().start(name));
  }

  private String signed(String upload, int number, byte[] content) {
    var address = store().sign(name, upload, number, content.length, TestUploads.sha256(content));
    var signature = SIGNATURE.matcher(address);
    assertThat(signature.find()).isTrue();
    remember(signature.group(1));
    return address;
  }

  @Test
  void twoPartsBecomeOneFile() throws Exception {
    assertThat(store().find(name)).isEmpty();
    var upload = started(name);
    assertThat(store().parts(name, upload)).hasValue(List.of());
    // The order doesn't matter, and neither does sending one again.
    assertThat(put(signed(upload, 2, LAST), LAST)).isTrue();
    assertThat(put(signed(upload, 1, FIRST), FIRST)).isTrue();
    assertThat(put(signed(upload, 1, FIRST), FIRST)).isTrue();
    var parts = store().parts(name, upload).orElseThrow();
    assertThat(parts).extracting(StoredPart::number).containsExactly(1, 2);
    assertThat(parts)
        .extracting(StoredPart::size)
        .containsExactly((long) FIRST.length, (long) LAST.length);
    assertThat(parts.get(0).checksum()).isEqualTo(TestUploads.sha256(FIRST));
    assertThat(parts.get(1).checksum()).isEqualTo(TestUploads.sha256(LAST));
    // One that is still being uploaded is no file.
    assertThat(store().find(name)).isEmpty();

    assertThat(store().complete(name, upload, parts)).isTrue();

    assertThat(store().find(name).orElseThrow().size()).isEqualTo(FIRST.length + LAST.length);
    assertThat(store().find(name).orElseThrow().tag()).isNotBlank();
    assertThat(store().parts(name, upload)).isEmpty();
    assertThat(put(signed(upload, 1, FIRST), FIRST)).isFalse();
  }

  @Test
  void onlyWhatWasSignedIsTaken() throws Exception {
    var upload = started(name);
    var address = signed(upload, 1, LAST);
    var same = LAST.clone();
    same[0]++;
    assertThat(put(address, same)).isFalse();
    assertThat(put(address, FIRST)).isFalse();
    assertThat(put(address, Arrays.copyOf(LAST, LAST.length - 1))).isFalse();
    assertThat(put(address, new byte[0])).isFalse();
    var number = address.replace("partNumber=1", "partNumber=2");
    assertThat(number).isNotEqualTo(address);
    assertThat(put(number, LAST)).isFalse();
    assertThat(put(address.replace(name.toString(), UUID.randomUUID().toString()), LAST)).isFalse();
    assertThat(put(address.replace(upload, started(name)), LAST)).isFalse();
    assertThat(put(address.substring(0, address.indexOf('?')), LAST)).isFalse();
    assertThat(store().parts(name, upload)).hasValue(List.of());
    assertThat(put(address, LAST)).isTrue();
  }

  @Test
  void onlyWholeListsAreCompleted() throws Exception {
    var upload = started(name);
    assertThat(put(signed(upload, 1, LAST), LAST)).isTrue();
    assertThat(put(signed(upload, 2, LAST), LAST)).isTrue();
    var parts = store().parts(name, upload).orElseThrow();
    // The first one is too small to stand before another one.
    assertThatThrownBy(() -> store().complete(name, upload, parts))
        .isInstanceOf(TemporarilyUnavailableException.class);
    var other = new StoredPart(1, LAST.length, parts.get(0).tag(), TestUploads.sha256(FIRST));
    assertThatThrownBy(() -> store().complete(name, upload, List.of(other)))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() -> store().complete(name, upload, List.of()))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThat(store().find(name)).isEmpty();
    assertThat(store().complete(name, upload, parts.subList(0, 1))).isTrue();
    // The answer was lost, so somebody asks again.
    assertThat(store().complete(name, upload, parts.subList(0, 1))).isFalse();
    assertThat(store().find(name).orElseThrow().size()).isEqualTo(LAST.length);
  }

  @Test
  void anUploadThatNobodyStartedIsMissing() {
    var upload = started(name);
    store().cancel(name, upload);
    assertThat(store().parts(name, upload)).isEmpty();
    assertThat(
            store()
                .complete(
                    name, upload, List.of(new StoredPart(1, 3, "abc", TestUploads.sha256(LAST)))))
        .isFalse();
  }

  /** Two unfinished ones and a file, all of one name. Those of another name stay. */
  @Test
  void cancellingLeavesNothingOfThisName() throws Exception {
    var other = UUID.randomUUID();
    var otherUpload = started(other);
    var whole = started(name);
    assertThat(put(signed(whole, 1, LAST), LAST)).isTrue();
    store().complete(name, whole, store().parts(name, whole).orElseThrow());
    var one = started(name);
    var two = started(name);
    var address = signed(one, 1, LAST);

    // Only one of them is known.
    store().cancel(name, one);

    assertThat(store().find(name)).isEmpty();
    assertThat(store().parts(name, one)).isEmpty();
    assertThat(store().parts(name, two)).isEmpty();
    assertThat(put(address, LAST)).isFalse();
    assertThat(store().parts(other, otherUpload)).hasValue(List.of());
    // Again, and for one that never was.
    store().cancel(name, one);
    store().cancel(name, null);
    store().cancel(UUID.randomUUID(), null);
    store().cancel(other, otherUpload);
    assertThat(store().parts(other, otherUpload)).isEmpty();
  }
}
