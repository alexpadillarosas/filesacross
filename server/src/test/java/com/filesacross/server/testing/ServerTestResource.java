package com.filesacross.server.testing;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.util.Map;

public class ServerTestResource implements QuarkusTestResourceLifecycleManager {

  private final TestDatabase database = new TestDatabase();

  @Override
  public Map<String, String> start() {
    database.start().migrate();
    return Map.of(
        "filesacross.email", SentEmails.FOLDER.toString(),
        "filesacross.files", StoredFiles.FOLDER.toString(),
        "filesacross.sending-address", SentEmails.FROM,
        "filesacross.staff-origin", Sites.STAFF_ORIGIN,
        "filesacross.visitor-origin", Sites.VISITOR_ORIGIN,
        "filesacross.db.url", database.url(),
        "filesacross.db.user", TestDatabase.APP,
        "filesacross.db.password", TestDatabase.APP_PASSWORD,
        "filesacross.authenticator-key", "dev-only-authenticator-key");
  }

  @Override
  public void stop() {
    database.close();
  }
}
