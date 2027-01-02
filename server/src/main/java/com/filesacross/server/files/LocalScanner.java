package com.filesacross.server.files;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.files.ScanResults;
import com.filesacross.server.aws.UploadHelper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Takes the place of the virus scanner on this computer. It knows nothing but the harmless text
 * with which everybody tries scanners (EICAR), and passes everything else, so it protects nobody.
 * Production can't start with it: {@link UploadStoreProducer}.
 *
 * <p>What it still had to scan is forgotten when the server stops. As with the real one, a new scan
 * is asked for some time later. A virus takes it some seconds, so that somebody can send the files
 * before it is found.
 */
class LocalScanner implements ScanResults {

  /** In parts, so that no scanner finds it in our own code. */
  private static final String KNOWN =
      "X5O!P%@AP[4\\PZX54(P^)7CC)7}" + "$EICAR-STANDARD-" + "ANTIVIRUS-TEST-FILE!$H+H*";

  /** A result that isn't removed comes again after so long, as from the real queue. */
  private static final Duration HIDDEN = Duration.ofSeconds(10);

  /** So much later it says that there is a virus. */
  private static final Duration SLOWER = Duration.ofSeconds(5);

  private static final Pattern FOUND = Pattern.compile("ok (\\d{1,13}) ([A-Za-z0-9-]{1,100})\n");

  /** Those without a removed result, and when each comes next, by the clock of the computer. */
  private final Map<UUID, Long> arrived = new ConcurrentHashMap<>();

  /** Those with a virus, once it was found. */
  private final Set<UUID> bad = ConcurrentHashMap.newKeySet();

  private final UploadHelper.Way store;
  private final LocalFiles files;

  /**
   * @param store asked directly, because the real scanner reads the store by itself too
   */
  LocalScanner(UploadHelper.Way store, LocalFiles files) {
    this.store = store;
    this.files = files;
  }

  /** The store has it. */
  void note(UUID name) {
    arrived.put(name, System.nanoTime());
  }

  @Override
  public List<Result> next() {
    var now = System.nanoTime();
    var name =
        arrived.entrySet().stream()
            .filter(one -> one.getValue() - now <= 0)
            .map(Map.Entry::getKey)
            .findFirst()
            .orElse(null);
    if (name == null) {
      return List.of();
    }
    arrived.put(name, now + HIDDEN.toNanos());
    var answer = store.ask("find " + name);
    if (answer.equals("missing\n")) {
      arrived.remove(name);
      return next();
    }
    var file = FOUND.matcher(answer);
    if (!file.matches()) {
      throw new TemporarilyUnavailableException("The scanner could not find a file");
    }
    var tag = file.group(2);
    var isVirus = files.with(name, tag, Long.parseLong(file.group(1)), 0, LocalScanner::isKnown);
    if (isVirus && bad.add(name)) {
      arrived.put(name, now + SLOWER.toNanos());
      return next();
    }
    return List.of(
        new Result(
            name,
            tag,
            "COMPLETED",
            isVirus ? "THREATS_FOUND" : "NO_THREATS_FOUND",
            List.of(),
            name.toString()));
  }

  private static boolean isKnown(Path file) {
    try (var content = Files.newInputStream(file)) {
      var known = KNOWN.getBytes(StandardCharsets.US_ASCII);
      var last = new StringBuilder();
      var block = new byte[1 << 16];
      for (var read = content.read(block); read >= 0; read = content.read(block)) {
        last.append(new String(block, 0, read, StandardCharsets.ISO_8859_1));
        if (last.indexOf(new String(known, StandardCharsets.ISO_8859_1)) >= 0) {
          return true;
        }
        // It can begin in one block and end in the next.
        last.delete(0, Math.max(0, last.length() - known.length));
      }
      return false;
    } catch (IOException e) {
      throw new TemporarilyUnavailableException("A file could not be scanned", e);
    }
  }

  @Override
  public void remove(Result result) {
    arrived.remove(result.storedName());
    bad.remove(result.storedName());
  }

  @Override
  public void scanAgain(UUID storedName) {
    note(storedName);
  }
}
