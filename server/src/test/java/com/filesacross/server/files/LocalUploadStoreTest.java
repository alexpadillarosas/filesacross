package com.filesacross.server.files;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.RecordStore.Copied;
import com.filesacross.core.files.ScanResults;
import com.filesacross.core.files.UploadStore;
import com.filesacross.server.testing.TestUploads;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.zip.Deflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;
import org.testcontainers.utility.DockerImageName;

/** The program that production uses, too, against a store that takes the place of Amazon S3. */
class LocalUploadStoreTest extends UploadStoreCases {

  private static final Path HELPER = Path.of("..").resolve(LocalUploadStore.HELPER);
  private static final String BUCKET = "invented-incoming";
  private static final String RECORDS = "invented-records";
  private static final String ADMINISTRATOR = "invented";
  private static final String PASSWORD = remember("invented-" + UUID.randomUUID());

  /** Of the server, which has exactly the rights of infra/records.yaml. */
  private static final String KEY = "server";

  private static final String SECRET = remember("invented-" + UUID.randomUUID());

  private static GenericContainer<?> server;
  private static HttpClient browser;

  @BeforeAll
  @SuppressWarnings("resource")
  static void start() throws IOException, InterruptedException {
    // The image is the same as in infra/tests/compose.yaml.
    var image =
        Pattern.compile("image: (\\S+/minio:\\S+)")
            .matcher(Files.readString(Path.of("../infra/tests/compose.yaml")));
    assertThat(image.find()).isTrue();
    server =
        new GenericContainer<>(DockerImageName.parse(image.group(1)))
            .withCreateContainerCmdModifier(
                command -> command.withUser("0").withEntrypoint("minio"))
            .withCommand("server", "/tmp/store", "--address", ":9000")
            .withEnv("MINIO_ROOT_USER", ADMINISTRATOR)
            .withEnv("MINIO_ROOT_PASSWORD", PASSWORD)
            .withEnv("MINIO_REGION", "ap-southeast-2")
            .withExposedPorts(9000)
            .waitingFor(Wait.forHttp("/minio/health/live"));
    server.start();
    server.copyFileToContainer(Transferable.of(rights()), "/tmp/rights.json");
    var made =
        server.execInContainer(
            "sh",
            "-c",
            """
            export MC_HOST_own=http://%s:%s@127.0.0.1:9000
            mc mb own/%s own/%s && mc admin user add own %s %s &&
              mc admin policy create own rights /tmp/rights.json &&
              mc admin policy attach own rights --user %s\
            """
                .formatted(ADMINISTRATOR, PASSWORD, BUCKET, RECORDS, KEY, SECRET, KEY));
    assertThat(made.getExitCode()).as(made.getStderr()).isZero();
    browser = HttpClient.newHttpClient();
  }

  /**
   * What the file for AWS lets the server do, so that a question that needs more fails here, too.
   * MinIO doesn't know the rights for the key, the queue and the scanner.
   */
  private static String rights() throws IOException, InterruptedException {
    var program =
        new ProcessBuilder(
                "node",
                "--input-type=module",
                "-e",
                """
                import { template } from './infra/tests/template.mjs';
                const { PolicyDocument } = template('records').Resources.RecordsRights.Properties;
                PolicyDocument.Statement =
                  PolicyDocument.Statement.filter(({ Sid }) =>
                    !['UseTheKey', 'ReadScanResults', 'AskForANewScan'].includes(Sid));
                console.log(JSON.stringify(PolicyDocument).replace(
                  /GetAtt:Incoming\\.Arn|Sub:\\$\\{Incoming\\.Arn\\}/g, 'arn:aws:s3:::%s').replace(
                  /GetAtt:Records\\.Arn|Sub:\\$\\{Records\\.Arn\\}/g, 'arn:aws:s3:::%s'));\
                """
                    .formatted(BUCKET, RECORDS))
            .directory(new File(".."))
            .redirectError(ProcessBuilder.Redirect.INHERIT)
            .start();
    var rights = new String(program.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(program.waitFor()).isZero();
    assertThat(rights).contains("s3:AbortMultipartUpload", "NotAction").doesNotContain("Arn");
    return rights;
  }

  @AfterAll
  static void stop() {
    if (browser != null) {
      browser.close();
    }
    if (server != null) {
      server.stop();
    }
  }

  private static String address() {
    return "http://%s:%d/%s".formatted(server.getHost(), server.getFirstMappedPort(), BUCKET);
  }

  private static LocalUploadStore store(String address, String secret) {
    return new LocalUploadStore(
        HELPER, address, Map.of("INCOMING_KEY", KEY, "INCOMING_SECRET", secret));
  }

  @Override
  UploadStore store() {
    return store(address(), SECRET);
  }

  @Override
  boolean put(String address, byte[] content) throws Exception {
    // With the checksum that fits, as a browser sends it. Only the signature says which one may.
    return status("PUT", address, content, TestUploads.sha256(content)) == 200;
  }

  private static int status(String method, String address, byte[] content, byte[] checksum)
      throws IOException, InterruptedException {
    var request =
        HttpRequest.newBuilder(URI.create(address))
            .method(
                method,
                content == null ? BodyPublishers.noBody() : BodyPublishers.ofByteArray(content));
    if (checksum != null) {
      request.header("x-amz-checksum-sha256", Base64.getEncoder().encodeToString(checksum));
    }
    return browser.send(request.build(), BodyHandlers.discarding()).statusCode();
  }

  /** Q-14: a file is there, and nobody gets it without a signature of ours. */
  @Test
  void nobodyReadsAFileWithWhatABrowserHas() throws Exception {
    var name = UUID.randomUUID();
    var content = new byte[] {1, 2, 3};
    var sum = TestUploads.sha256(content);
    var upload = store().start(name);
    var signed = store().sign(name, upload, 1, content.length, sum);
    // The right checksum in the header with another content, and none at all.
    assertThat(status("PUT", signed, new byte[] {1, 2, 4}, sum)).isEqualTo(400);
    assertThat(status("PUT", signed, content, null)).isIn(400, 403);
    assertThat(status("PUT", signed, content, sum)).isEqualTo(200);
    // Nor does it complete the upload: only the server does.
    var parts = store().parts(name, upload).orElseThrow();
    var complete =
        """
        <CompleteMultipartUpload><Part><PartNumber>1</PartNumber><ETag>"%s"</ETag><ChecksumSHA256>%s\
        </ChecksumSHA256></Part></CompleteMultipartUpload>\
        """
            .formatted(parts.getFirst().tag(), Base64.getEncoder().encodeToString(sum))
            .getBytes(StandardCharsets.UTF_8);
    assertThat(status("POST", signed, complete, sum)).isIn(400, 403);
    assertThat(store().find(name)).isEmpty();
    assertThat(store().complete(name, upload, parts)).isTrue();
    var file = address() + "/" + name;
    for (var method : new String[] {"GET", "HEAD", "PUT", "POST", "DELETE"}) {
      // The store doesn't even understand such a POST.
      assertThat(status(method, file, null, null))
          .as(method)
          .isEqualTo(method.equals("POST") ? 400 : 403);
      if (!method.equals("PUT")) {
        assertThat(status(method, signed, null, null)).as(method).isIn(400, 403);
        assertThat(status(method, signed, null, sum)).as(method).isIn(400, 403);
      }
    }
    assertThat(store().find(name).orElseThrow().size()).isEqualTo(content.length);
    assertThat(status("GET", address() + "?list-type=2", null, null)).isEqualTo(403);
    assertThat(signed).contains("X-Amz-Expires=300");
    assertThat(status("PUT", signed.replace("Expires=300", "Expires=900"), content, sum))
        .isEqualTo(403);
  }

  private static final Path FETCH = Path.of("..").resolve(LocalFiles.FETCH);

  private static LocalFiles files() {
    return new LocalFiles(
        FETCH,
        Path.of("..").resolve(LocalFiles.CHECK),
        address(),
        Map.of("INCOMING_KEY", KEY, "INCOMING_SECRET", SECRET));
  }

  private UUID whole(byte[] content) throws Exception {
    var name = UUID.randomUUID();
    var sum = TestUploads.sha256(content);
    var upload = store().start(name);
    assertThat(status("PUT", store().sign(name, upload, 1, content.length, sum), content, sum))
        .isEqualTo(200);
    assertThat(store().complete(name, upload, store().parts(name, upload).orElseThrow())).isTrue();
    return name;
  }

  /** Story 4.3: with the same rights, one program can get a file for its check. */
  @Test
  void theCheckGetsExactlyTheFileThatWasScanned() throws Exception {
    var content = "Invented content".getBytes(StandardCharsets.UTF_8);
    var name = whole(content);
    var tag = store().find(name).orElseThrow().tag();
    var folder = new Path[1];
    var read =
        files()
            .with(
                name,
                tag,
                content.length,
                0,
                file -> {
                  folder[0] = file.getParent();
                  try {
                    return Files.readAllBytes(file);
                  } catch (IOException e) {
                    throw new UncheckedIOException(e);
                  }
                });
    assertThat(read).isEqualTo(content);
    assertThat(folder[0]).doesNotExist();
    assertThatThrownBy(() -> files().with(name, "another", content.length, 0, file -> file))
        .isInstanceOf(TemporarilyUnavailableException.class);
    store().cancel(name, null);
    assertThatThrownBy(() -> files().with(name, tag, content.length, 0, file -> file))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  private static LocalRecordStore records() {
    return new LocalRecordStore(
        Path.of("..").resolve(LocalRecordStore.HELPER),
        address(),
        Map.of(
            "INCOMING_KEY",
            KEY,
            "INCOMING_SECRET",
            SECRET,
            "RECORDS_ADDRESS",
            address().replace(BUCKET, RECORDS),
            "RECORD_SECONDS",
            "20"));
  }

  /** What lies in the store of the Records, as its administrator sees it. */
  private static String received(UUID name) throws IOException, InterruptedException {
    return server
        .execInContainer(
            "sh",
            "-c",
            "export MC_HOST_own=http://%s:%s@127.0.0.1:9000; mc cat own/%s/%s"
                .formatted(ADMINISTRATOR, PASSWORD, RECORDS, name))
        .getStdout();
  }

  /** Story 4.6: with the same rights, one program copies what was scanned, and deletes copies. */
  @Test
  void aPracticeGetsExactlyTheFileThatWasScanned() throws Exception {
    var name = whole("Invented content".getBytes(StandardCharsets.UTF_8));
    var tag = store().find(name).orElseThrow().tag();
    assertThat(records().copy(name, tag, 16)).isEqualTo(Copied.YES);
    assertThat(received(name)).isEqualTo("Invented content");
    assertThat(records().find(name)).hasValue(16);
    // Again is no harm, and the first one stays where it arrived.
    assertThat(records().copy(name, tag, 16)).isEqualTo(Copied.YES);
    assertThat(store().find(name)).isPresent();

    records().remove(name);
    assertThat(received(name)).isEmpty();
    assertThat(records().find(name)).isEmpty();
    records().remove(name);
    assertThat(store().find(name)).isPresent();
  }

  @Test
  void anotherFileUnderTheSameNameIsNeverTakenForIt() throws Exception {
    var name = whole("Invented content".getBytes(StandardCharsets.UTF_8));
    var tag = store().find(name).orElseThrow().tag();
    assertThat(records().copy(name, "0".repeat(32), 16)).isEqualTo(Copied.CHANGED);
    assertThat(received(name)).isEmpty();
    assertThat(records().copy(name, tag, 17)).isEqualTo(Copied.CHANGED);
    store().cancel(name, null);
    assertThat(records().copy(name, tag, 16)).isEqualTo(Copied.GONE);
  }

  /** As Amazon S3 gives it for a file in parts: it isn't the sum of what is in the file. */
  @Test
  void aFileOfSeveralPartsIsKnownByItsTagToo() throws Exception {
    var name = UUID.randomUUID();
    var first = new byte[5 * 1024 * 1024];
    var second = "and the rest".getBytes(StandardCharsets.UTF_8);
    var upload = store().start(name);
    var number = 0;
    for (var part : new byte[][] {first, second}) {
      number++;
      var sum = TestUploads.sha256(part);
      var signed = store().sign(name, upload, number, part.length, sum);
      assertThat(status("PUT", signed, part, sum)).isEqualTo(200);
    }
    var parts = store().parts(name, upload).orElseThrow();
    assertThat(store().complete(name, upload, parts)).isTrue();
    var found = store().find(name).orElseThrow();
    assertThat(found.tag()).endsWith("-2");
    assertThat(records().copy(name, found.tag(), found.size())).isEqualTo(Copied.YES);
    records().remove(name);
  }

  /** The stand-in for development. Its result comes again until it is removed. */
  @Test
  void theStandInForTheScannerKnowsOnlyTheTextThatEverybodyUses() throws Exception {
    var keys = Map.of("INCOMING_KEY", KEY, "INCOMING_SECRET", SECRET);
    var scanner =
        new LocalScanner(
            question -> LocalUploadStore.ask(HELPER, address(), keys, question, true), files());
    assertThat(scanner.next()).isEmpty();
    // In parts, so that no scanner finds it in this repository.
    var known = "X5O!P%@AP[4\\PZX54(P^)7CC)7}" + "$EICAR-STANDARD-" + "ANTIVIRUS-TEST-FILE!$H+H*";
    var bad = whole((" ".repeat((1 << 16) - 20) + known).getBytes(StandardCharsets.US_ASCII));
    scanner.note(bad);
    // It takes some seconds, so that something can happen before.
    assertThat(scanner.next()).isEmpty();
    var result = first(scanner);
    assertThat(result.storedName()).isEqualTo(bad);
    assertThat(result.tag()).isEqualTo(store().find(bad).orElseThrow().tag());
    assertThat(result.result()).isEqualTo("THREATS_FOUND");
    assertThat(scanner.next()).isEmpty();
    scanner.remove(result);
    var good = whole("Invented".getBytes(StandardCharsets.US_ASCII));
    scanner.scanAgain(good);
    assertThat(scanner.next().getFirst().result()).isEqualTo("NO_THREATS_FOUND");
    scanner.note(UUID.randomUUID());
    assertThat(scanner.next()).isEmpty();
    // As a program that packs without making smaller, it leaves the text in a ZIP as it is.
    var packed = new ByteArrayOutputStream();
    try (var zip = new ZipOutputStream(packed)) {
      zip.setLevel(Deflater.NO_COMPRESSION);
      zip.putNextEntry(new ZipEntry("invented.txt"));
      zip.write(known.getBytes(StandardCharsets.US_ASCII));
    }
    var inZip = whole(packed.toByteArray());
    scanner.note(inZip);
    assertThat(first(scanner).result()).isEqualTo("THREATS_FOUND");
  }

  private static ScanResults.Result first(LocalScanner scanner) throws InterruptedException {
    for (var tries = 0; tries < 100; tries++) {
      var found = scanner.next();
      if (!found.isEmpty()) {
        return found.getFirst();
      }
      Thread.sleep(100);
    }
    throw new AssertionError("No result within 10 seconds");
  }

  /** The program says why in its own log, and nobody here learns whether something happened. */
  @ParameterizedTest
  @ValueSource(strings = {"another secret", "nobody listens"})
  void aStoreThatRefusesOrIsAwayIsNoAnswer(String why) {
    var store =
        why.equals("nobody listens")
            ? store("http://127.0.0.1:1/" + BUCKET, SECRET)
            : store(address(), "another-secret");
    var name = UUID.randomUUID();
    assertThatThrownBy(() -> store.start(name)).isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() -> store.find(name)).isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() -> store.cancel(name, null))
        .isInstanceOf(TemporarilyUnavailableException.class);
    assertThatThrownBy(() -> store.parts(name, "abc"))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }

  @Test
  void withoutTheProgramNothingIsKnown() {
    var store = new LocalUploadStore(Path.of("/nowhere"), address());
    assertThatThrownBy(() -> store.find(UUID.randomUUID()))
        .isInstanceOf(TemporarilyUnavailableException.class);
  }
}
