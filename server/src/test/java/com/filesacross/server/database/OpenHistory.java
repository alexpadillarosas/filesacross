package com.filesacross.server.database;

import java.util.List;

/** For tests in other packages: {@link PracticeTablesTest} compares it with the policies. */
public final class OpenHistory {

  private OpenHistory() {}

  /** The kinds of History entries that the Super Admin can read while acting in a practice. */
  public static List<String> whileHelping() {
    return PracticeTables.OPEN_WHILE_HELPING.get("core.history").stream()
        .filter(command -> command.startsWith("SELECT "))
        .flatMap(command -> List.of(command.split(" ")).stream().skip(1))
        .toList();
  }
}
