package com.filesacross.server.testing;

import io.quarkus.test.common.QuarkusTestResourceLifecycleManager;
import java.util.Map;

public class ServerTestResource implements QuarkusTestResourceLifecycleManager {

  private final TestDatabase database = new TestDatabase();

  @Override
  public Map<String, String> start() {
    database.start().migrate();
    return Map.ofEntries(
        Map.entry("filesacross.email", SentEmails.FOLDER.toString()),
        Map.entry("filesacross.files", StoredFiles.FOLDER.toString()),
        Map.entry("filesacross.sending-address", SentEmails.FROM),
        Map.entry("filesacross.staff-origin", Sites.STAFF_ORIGIN),
        Map.entry("filesacross.visitor-origin", Sites.VISITOR_ORIGIN),
        Map.entry("filesacross.db.url", database.url()),
        Map.entry("filesacross.db.user", TestDatabase.APP),
        Map.entry("filesacross.db.password", TestDatabase.APP_PASSWORD),
        Map.entry("filesacross.authenticator-key", "dev-only-authenticator-key"),
        Map.entry("filesacross.link-key-version", "1"),
        Map.entry("filesacross.link-key", "dev-only-link-key"),
        Map.entry("filesacross.form-by-email.enabled", "true"),
        Map.entry("filesacross.paper-form.enabled", "true"),
        Map.entry("filesacross.public-pages", "open"));
  }

  @Override
  public void stop() {
    database.close();
  }
}
