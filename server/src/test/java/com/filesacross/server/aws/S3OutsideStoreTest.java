package com.filesacross.server.aws;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.outside.EntryRefusedException;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.server.files.LocalOutsideStore;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * With a stand-in for infra/server/bin/log-one. The real one is tried by
 * infra/tests/check-release.sh, with a stand-in for Amazon S3.
 */
class S3OutsideStoreTest {

  private static final OutsideEntry ENTRY =
      new OutsideEntry(
          UUID.fromString("0190c1a0-0000-4000-8000-000000000001"),
          12,
          UUID.fromString("0190c1a0-0000-4000-8000-000000000002"),
          OutsideEntry.Kind.REQUEST_WITHDRAWN,
          UUID.fromString("0190c1a0-0000-4000-8000-000000000003"),
          UUID.fromString("0190c1a0-0000-4000-8000-000000000004"),
          null,
          Instant.parse("2026-12-24T01:00:00.123456Z"));

  private static final String QUESTION =
      "add 1 0190c1a0-0000-4000-8000-000000000001 12 0190c1a0-0000-4000-8000-000000000002"
          + " REQUEST_WITHDRAWN 0190c1a0-0000-4000-8000-000000000003"
          + " 0190c1a0-0000-4000-8000-000000000004 - 2026-12-24T01:00:00.123456Z\n";

  private Path folder;
  private ServerSocketChannel server;
  private final CompletableFuture<String> question = new CompletableFuture<>();

  @BeforeEach
  void listen() throws IOException {
    // Not @TempDir: the path of such a socket can have only about 100 characters.
    folder = Files.createTempDirectory(Path.of("/tmp"), "fa-log");
    server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
    server.bind(UnixDomainSocketAddress.of(folder.resolve("s")));
  }

  @AfterEach
  void stop() throws IOException {
    server.close();
    Files.deleteIfExists(folder.resolve("s"));
    Files.delete(folder);
  }

  private S3OutsideStore store() {
    return new S3OutsideStore(folder.resolve("s"), Duration.ofSeconds(2), Duration.ofSeconds(10));
  }

  private void answerWith(String answer) {
    Thread.ofVirtual()
        .start(() -> {
          try (var connection = server.accept()) {
            var in = ByteBuffer.allocate(QUESTION.length());
            while (in.hasRemaining() && connection.read(in) >= 0) {
              // until all of it is there
            }
            question.complete(new String(in.array(), UTF_8));
            connection.write(UTF_8.encode(answer));
          } catch (IOException e) {
            question.completeExceptionally(e);
          }
        });
  }

  @Test
  void anEntryIsOneLine() throws Exception {
    answerWith("ok\n");
    store().add(ENTRY);
    assertThat(question.get()).isEqualTo(QUESTION);
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "failed\n", "ok", "ok\nok\n", "missing\n"})
  void onlyOkMeansThatItIsThere(String answer) {
    answerWith(answer);
    assertThatThrownBy(() -> store().add(ENTRY))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  @Test
  void refusedMeansNever() {
    answerWith("refused\n");
    assertThatThrownBy(() -> store().add(ENTRY)).isInstanceOf(EntryRefusedException.class);
  }

  /**
   * The real program for one question, with a stand-in for the command of AWS that puts the file
   * into a folder. What it stores is what the folder for development stores, for every kind.
   */
  @ParameterizedTest
  @EnumSource(OutsideEntry.Kind.class)
  void bothStoresHaveTheSameNamesAndContents(OutsideEntry.Kind kind, @TempDir Path stores)
      throws Exception {
    var entry =
        new OutsideEntry(
            ENTRY.line(),
            ENTRY.number(),
            ENTRY.id(),
            kind,
            ENTRY.practice(),
            ENTRY.subject(),
            kind == OutsideEntry.Kind.ADDRESS_STOPPED ? UUID.randomUUID() : null,
            ENTRY.at());
    var aws = Files.createDirectories(stores.resolve("bin")).resolve("aws");
    Files.writeString(
        aws,
        """
        #!/usr/bin/env bash
        while [ $# -gt 0 ]; do
          case $1 in --key) key=$2 ;; --body) body=$2 ;; esac
          shift
        done
        mkdir -p "$(dirname "$STORE/$key")" && cp "$body" "$STORE/$key"
        """);
    assertThat(aws.toFile().setExecutable(true)).isTrue();
    Thread.ofVirtual().start(() -> askTheRealOne(stores));
    store().add(entry);
    new LocalOutsideStore(stores.resolve("local")).add(entry);
    assertThat(contentsOf(stores.resolve("s3")))
        .hasSize(1)
        .containsEntry(entry.name(), entry.text() + "\n")
        .isEqualTo(contentsOf(stores.resolve("local")));
  }

  private void askTheRealOne(Path stores) {
    try (var connection = server.accept()) {
      var program =
          new ProcessBuilder(
              "bash", Path.of("../infra/server/bin/log-one").toRealPath().toString());
      var settings = program.environment();
      settings.put("PATH", stores.resolve("bin") + ":" + settings.get("PATH"));
      settings.put("STORE", stores.resolve("s3").toString());
      settings.put("RUNTIME_DIRECTORY", stores.toString());
      settings.put("AWS_REGION", "invented");
      settings.put("CHANGES_BUCKET", "invented");
      var running = program.redirectError(ProcessBuilder.Redirect.DISCARD).start();
      // The question is shorter than this, and it comes at once.
      var in = ByteBuffer.allocate(1000);
      while (in.position() == 0 || in.get(in.position() - 1) != '\n') {
        if (connection.read(in) < 0) {
          break;
        }
      }
      try (var question = running.getOutputStream()) {
        question.write(in.array(), 0, in.position());
      }
      connection.write(ByteBuffer.wrap(running.getInputStream().readAllBytes()));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Map<String, String> contentsOf(Path folder) throws IOException {
    try (var files = Files.walk(folder)) {
      return files
          .filter(Files::isRegularFile)
          .collect(
              Collectors.toMap(
                  file -> folder.relativize(file).toString(), S3OutsideStoreTest::read));
    }
  }

  private static String read(Path file) {
    try {
      return Files.readString(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  @Test
  void aServiceThatIsNotThereIsAFailure() {
    var nobody =
        new S3OutsideStore(folder.resolve("none"), Duration.ofSeconds(1), Duration.ofSeconds(1));
    assertThatThrownBy(() -> nobody.add(ENTRY)).isInstanceOf(TemporarilyUnavailableException.class);
  }
}
