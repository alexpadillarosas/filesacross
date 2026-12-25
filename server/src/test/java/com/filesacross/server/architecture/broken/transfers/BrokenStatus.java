package com.filesacross.server.architecture.broken.transfers;

/** Breaks AD-5 on purpose: only RequestLifecycle may write a Request. Each text is one way. */
public class BrokenStatus {

  String plain() {
    return "UPDATE transfers.request SET status = 'SENT'";
  }

  String overSeveralLines() {
    return """
    insert into
      "transfers"."request" (status) VALUES ('SENT')\
    """;
  }

  String removed() {
    return "DELETE FROM ONLY transfers.request";
  }

  String tableFromElsewhere(String table) {
    return "UPDATE " + table + " SET status = 'SENT'";
  }

  String tableOfTheSchema(String table) {
    return "INSERT INTO transfers." + table + " DEFAULT VALUES";
  }

  String inParts(String table) {
    return new StringBuilder("MERGE INTO ").append(table).toString();
  }

  String withoutTheSchema() {
    return "TRUNCATE request";
  }

  String formatted(String table) {
    return "UPDATE %s SET status = 'SENT'".formatted(table);
  }

  String formattedInTheSchema(String table) {
    return "UPDATE transfers.%s SET status = 'SENT'".formatted(table);
  }

  String signature() {
    return "UPDATE transfers.signing_pack SET version = 1, signed_at = now()";
  }

  /** These are allowed: another table, and only reading. */
  String allowed() {
    return "UPDATE transfers.request_note SET a = 1"
        + "; SELECT status FROM transfers.request FOR UPDATE";
  }
}
