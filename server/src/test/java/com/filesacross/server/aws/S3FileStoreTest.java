package com.filesacross.server.aws;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * With a stand-in for infra/server/bin/file-one. The real one is tried by
 * infra/tests/check-release.sh, with a stand-in for Amazon S3.
 */
class S3FileStoreTest {

  private static final UUID NAME = UUID.fromString("0190c1a0-0000-4000-8000-000000000001");

  /** Every byte, also those that end a line or a text. */
  private static final byte[] CONTENT = new byte[70_000];

  static {
    for (var place = 0; place < CONTENT.length; place++) {
      CONTENT[place] = (byte) place;
    }
  }

  private Path folder;
  private ServerSocketChannel server;
  private final CompletableFuture<byte[]> question = new CompletableFuture<>();

  @BeforeEach
  void listen() throws IOException {
    // Not @TempDir: the path of such a socket can have only about 100 characters.
    folder = Files.createTempDirectory(Path.of("/tmp"), "fa-files");
    server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
    server.bind(UnixDomainSocketAddress.of(folder.resolve("s")));
  }

  @AfterEach
  void stop() throws IOException {
    server.close();
    Files.deleteIfExists(folder.resolve("s"));
    Files.delete(folder);
  }

  private S3FileStore store() {
    return new S3FileStore(folder.resolve("s"), Duration.ofSeconds(2), Duration.ofSeconds(2));
  }

  /**
   * @param size of the whole question. Linux calls a connection broken when the other side closes it
   *     before it has read everything
   */
  private void answerWith(int size, byte[] answer) {
    Thread.ofVirtual()
        .start(() -> {
          try (var connection = server.accept()) {
            var in = ByteBuffer.allocate(size);
            while (in.hasRemaining() && connection.read(in) >= 0) {
              // until all of it is there
            }
            question.complete(in.array());
            var out = ByteBuffer.wrap(answer);
            while (out.hasRemaining()) {
              connection.write(out);
            }
          } catch (IOException e) {
            question.completeExceptionally(e);
          }
        });
  }

  private static int size(String line) {
    return line.getBytes(ISO_8859_1).length;
  }

  private static byte[] bytes(String line, byte[] content) {
    var all = new ByteArrayOutputStream();
    all.writeBytes(line.getBytes(ISO_8859_1));
    all.writeBytes(content);
    return all.toByteArray();
  }

  @Test
  void aFileFollowsTheLineThatNamesIt() throws Exception {
    var expected = bytes("add evidence " + NAME + " 70000\n", CONTENT);
    answerWith(expected.length, bytes("ok\n", new byte[0]));
    store().add(Place.EVIDENCE, NAME, CONTENT);
    assertThat(question.get()).isEqualTo(expected);
  }

  @Test
  void aFileComesBackAsItIs() throws Exception {
    var expected = bytes("read evidence " + NAME + " 70000\n", new byte[0]);
    answerWith(expected.length, bytes("ok 70000\n", CONTENT));
    assertThat(store().read(Place.EVIDENCE, NAME, 70_000)).contains(CONTENT);
    assertThat(question.get()).isEqualTo(expected);
  }

  /** Then the vault sees that it isn't the one that was stored. */
  @Test
  void oneByteMoreThanWantedCanBeRead() {
    answerWith(size("read evidence " + NAME + " 69999\n"), bytes("ok 70000\n", CONTENT));
    assertThat(store().read(Place.EVIDENCE, NAME, 69_999).orElseThrow()).hasSize(70_000);
  }

  @Test
  void aMissingFileIsNoFailure() {
    answerWith(size("read evidence " + NAME + " 9\n"), bytes("missing\n", new byte[0]));
    assertThat(store().read(Place.EVIDENCE, NAME, 9)).isEmpty();
  }

  /** A connection that breaks, or a program that is stopped, says nothing about the file. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "failed\n",
        "ok\n",
        "ok 4\nabc",
        "ok 3\nabcd",
        "ok 3 abc",
        "ok 99999999999\n",
        "ok -1\n",
        "missing it\n"
      })
  void whateverElseItSaysNobodyKnows(String answer) {
    answerWith(size("read evidence " + NAME + " 9\n"), answer.getBytes(ISO_8859_1));
    assertThatThrownBy(() -> store().read(Place.EVIDENCE, NAME, 9))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "failed\n", "ok", "ok\nok\n"})
  void onlyOkMeansThatItIsStored(String answer) {
    answerWith(size("add evidence " + NAME + " 3\n") + 3, answer.getBytes(ISO_8859_1));
    assertThatThrownBy(() -> store().add(Place.EVIDENCE, NAME, new byte[3]))
        .isInstanceOf(TemporarilyUnavailableException.class)
        .hasMessageContaining("could not add a file");
  }

  @Test
  void aFileIsRemovedByItsName() throws Exception {
    var expected = bytes("remove evidence " + NAME + "\n", new byte[0]);
    answerWith(expected.length, bytes("ok\n", new byte[0]));
    store().remove(Place.EVIDENCE, NAME);
    assertThat(question.get()).isEqualTo(expected);
  }

  /** For how long, the question doesn't say. */
  @Test
  void aFileIsLockedByItsName() throws Exception {
    var expected = bytes("lock evidence " + NAME + "\n", new byte[0]);
    answerWith(expected.length, bytes("ok\n", new byte[0]));
    store().lock(Place.EVIDENCE, NAME);
    assertThat(question.get()).isEqualTo(expected);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "failed\n", "missing\n"})
  void onlyOkMeansThatItIsLocked(String answer) {
    answerWith(size("lock evidence " + NAME + "\n"), answer.getBytes(ISO_8859_1));
    assertThatThrownBy(() -> store().lock(Place.EVIDENCE, NAME))
        .isInstanceOf(TemporarilyUnavailableException.class)
        .hasMessageContaining("could not lock a file");
  }

  @Test
  void aServiceThatIsNotThereIsAFailure() {
    var nobody =
        new S3FileStore(folder.resolve("none"), Duration.ofSeconds(1), Duration.ofSeconds(1));
    assertThatThrownBy(() -> nobody.remove(Place.EVIDENCE, NAME))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }
}
