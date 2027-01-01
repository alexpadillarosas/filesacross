package com.filesacross.server.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.server.aws.UploadHelper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Incoming files in a store on this computer, for development and the browser tests. It starts the
 * same program as production, so the signatures are real. Production doesn't start with it, and
 * uses {@link com.filesacross.server.aws.S3UploadStore}.
 *
 * <p>The keys of that store are in the environment of this server, where the program finds them.
 */
public class LocalUploadStore extends UploadHelper {

  /** From the main folder of the repository, where start.sh and scripts/e2e.sh start the server. */
  static final Path HELPER = Path.of("infra/server/bin/upload-one");

  private static final Duration LONGEST = Duration.ofSeconds(22);

  public LocalUploadStore(Path helper, String address) {
    this(helper, address, Map.of());
  }

  /**
   * @param arrived hears of each file that is whole now, as the virus scanner does at AWS
   */
  LocalUploadStore(Path helper, String address, Consumer<UUID> arrived) {
    super(question -> {
      var answer = ask(helper, address, Map.of(), question, true);
      if (question.startsWith("complete ") && answer.equals("ok\n")) {
        arrived.accept(UUID.fromString(question.split(" ", 3)[1]));
      }
      return answer;
    });
  }

  /**
   * @param more for the environment of the program, beside that of this server
   */
  LocalUploadStore(Path helper, String address, Map<String, String> more) {
    super(question -> ask(helper, address, more, question, true));
  }

  /**
   * @param isHeard whether what it says about a failure goes to the log
   */
  static String ask(
      Path helper, String address, Map<String, String> more, String question, boolean isHeard) {
    var command = new ProcessBuilder(helper.toAbsolutePath().toString());
    command.environment().put("INCOMING_ADDRESS", address);
    command.environment().put("AWS_REGION", "ap-southeast-2");
    command.environment().putAll(more);
    // What it says about a failure holds no secret: see there.
    command.redirectError(
        isHeard ? ProcessBuilder.Redirect.INHERIT : ProcessBuilder.Redirect.DISCARD);
    try {
      var program = command.start();
      try {
        try (var out = program.getOutputStream()) {
          out.write((question + "\n").getBytes(StandardCharsets.US_ASCII));
        }
        // It ends by itself, after 20 seconds for uploads, whatever the store does.
        var answer = new String(program.getInputStream().readAllBytes(), StandardCharsets.US_ASCII);
        if (!program.waitFor(LONGEST.toSeconds(), TimeUnit.SECONDS)) {
          throw new TemporarilyUnavailableException("The upload store doesn't answer");
        }
        return answer;
      } finally {
        program.destroyForcibly();
      }
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("The upload store can't be asked", e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new TemporarilyUnavailableException("The wait for the upload store was interrupted", e);
    }
  }
}
