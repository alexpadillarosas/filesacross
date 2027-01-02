package com.filesacross.server.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.FilePurpose.Place;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.files.ScanStore;
import com.filesacross.server.aws.GivenContent;
import com.filesacross.server.aws.PaperHelper;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Scans of forms on paper on this computer, for development and the browser tests. They arrive in
 * the store there, which the same program reads as in production. Signed Forms lie in a folder
 * here, so what stays goes there. Production can't start with it: {@link UploadStoreProducer}.
 *
 * <p>Here a whole scan is in memory for a moment, because {@link FileStore} wants it so.
 */
class LocalScanStore implements ScanStore {

  static final Path HELPER = Path.of("infra/server/bin/paper-one");

  /** More than any setting allows. */
  private static final int MOST = 64 * 1024 * 1024;

  private final Path helper;
  private final String incoming;
  private final FileStore files;
  private final PaperHelper arrived;

  /**
   * @param incoming the address of the store in which files arrive
   */
  LocalScanStore(Path helper, String incoming, FileStore files) {
    this.helper = helper;
    this.incoming = incoming;
    this.files = files;
    this.arrived =
        new PaperHelper(
            question -> LocalUploadStore.ask(helper, incoming, Map.of(), question, true),
            this::give);
  }

  /** The program ends by itself, whether or not somebody reads what it gives. */
  private Optional<Content> give(String question, int most, Runnable ended) {
    var command = new ProcessBuilder(helper.toAbsolutePath().toString());
    command.environment().put("INCOMING_ADDRESS", incoming);
    command.environment().put("AWS_REGION", "ap-southeast-2");
    command.redirectError(ProcessBuilder.Redirect.INHERIT);
    Process program;
    try {
      program = command.start();
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("A scan can't be read", e);
    }
    program.onExit().thenRun(ended);
    var given = Optional.<Content>empty();
    try {
      try (var out = program.getOutputStream()) {
        out.write((question + "\n").getBytes(StandardCharsets.US_ASCII));
      }
      given = GivenContent.read(program.getInputStream(), program::destroyForcibly);
      return given;
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("A scan can't be read", e);
    } finally {
      if (given.isEmpty()) {
        program.destroyForcibly();
      }
    }
  }

  @Override
  public Optional<Sum> sum(UUID name, String tag) {
    return arrived.sum(name, tag);
  }

  @Override
  public void keep(UUID name, String tag, UUID copy, Sum sum) {
    try (var scan = arrived.arrived(name, tag, sum.size(), () -> {}).orElseThrow(this::failed)) {
      var content = scan.stream().readNBytes(sum.size() + 1);
      if (!MessageDigest.isEqual(hash(content), sum.hash())) {
        throw failed();
      }
      files.add(Place.EVIDENCE, copy, content);
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("A scan can't be read", e);
    }
  }

  private TemporarilyUnavailableException failed() {
    return new TemporarilyUnavailableException("A scan isn't what it was");
  }

  @Override
  public Optional<Content> arrived(UUID name, String tag, int most, Runnable ended) {
    return arrived.arrived(name, tag, most, ended);
  }

  @Override
  public Optional<Content> kept(UUID copy, Sum sum, Runnable ended) {
    return files
        .read(Place.EVIDENCE, copy, Math.min(MOST, sum.size()))
        .filter(content -> MessageDigest.isEqual(hash(content), sum.hash()))
        .map(content -> new GivenContent(content.length, new ByteArrayInputStream(content), ended));
  }

  private static byte[] hash(byte[] content) {
    try {
      return MessageDigest.getInstance("SHA-256").digest(content);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e); // every Java has it
    }
  }
}
