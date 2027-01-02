package com.filesacross.server.aws;

import com.filesacross.core.TemporarilyUnavailableException;
import com.filesacross.core.outside.EntryRefusedException;
import com.filesacross.core.outside.OutsideEntry;
import com.filesacross.core.outside.OutsideStore;
import java.nio.file.Path;
import java.time.Duration;

/**
 * The log outside the database in Amazon S3. As {@link S3FileStore}, it asks a small program on the
 * same computer: infra/server/bin/log-one. The only question is one line, "add" and the {@link
 * OutsideEntry#text}. The answer "ok" also comes when that entry is there already, "refused" means
 * that this is no entry that it will ever take, and with every other one nobody knows. Tested with
 * a stand-in, and not yet with AWS.
 */
public class S3OutsideStore implements OutsideStore {

  /** As in infra/server/units/filesacross-log.socket. */
  public static final Path SOCKET = Path.of("/run/filesacross-log.sock");

  /** One fewer than MaxConnections of the socket. */
  private static final int AT_ONCE = 1;

  private final HelperSocket service;

  /** The answer may take longer than RuntimeMaxSec in filesacross-log@.service. */
  public S3OutsideStore(Path socket) {
    this(socket, Duration.ofSeconds(3), Duration.ofSeconds(12));
  }

  S3OutsideStore(Path socket, Duration longestWait, Duration longestAnswer) {
    service = new HelperSocket(socket, "log store", AT_ONCE, longestWait, longestAnswer);
  }

  @Override
  public void add(OutsideEntry entry) {
    switch (service.ask("add " + entry.text())) {
      case "ok\n" -> {
        // It is there.
      }
      case "refused\n" -> throw new EntryRefusedException("The log store takes no such entry");
      default -> throw new TemporarilyUnavailableException("The log store could not add an entry");
    }
  }
}
