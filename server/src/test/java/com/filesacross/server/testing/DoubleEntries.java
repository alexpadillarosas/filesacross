package com.filesacross.server.testing;

import static com.filesacross.server.testing.KnownSecrets.remember;
import static com.filesacross.server.testing.SignInHelper.postIn;

import com.filesacross.server.testing.TwoPractices.Practice;
import io.restassured.response.Response;
import jakarta.enterprise.context.ApplicationScoped;
import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

/** Entries of the Directory that look alike, and what the Super Admin decides about them. */
@ApplicationScoped
public class DoubleEntries {

  public static final String PHONE = remember("0255501010");

  private final SignInHelper helper;
  private final Clock clock;

  DoubleEntries(SignInHelper helper, Clock clock) {
    this.helper = helper;
    this.clock = clock;
  }

  /**
   * Somebody of a practice added this one just now.
   *
   * @param waits whether it looked like an earlier one
   */
  public UUID add(Practice by, String name, String suburb, String phone, boolean waits) {
    var id = UUID.randomUUID();
    helper.asAdministrator(
        """
        INSERT INTO transfers.directory_entry (id, name, suburb, state, phone, listing,
            needs_approval)
          VALUES ('%1$s', '%2$s', '%3$s', 'NSW', '%4$s', 'https://listing.example/%1$s', %5$s);
        INSERT INTO transfers.directory_addition (entry_id, added_by, added_at, form_id,
            unconfirmed_email, practice_id)
          VALUES ('%1$s', '%6$s', '%7$s', gen_random_uuid(), '%1$s@typed.example', '%8$s')\
        """
            .formatted(
                id,
                name,
                suburb,
                remember(phone),
                waits,
                by.practiceAdmin(),
                clock.instant(),
                by.id()));
    return id;
  }

  /** The same phone number as the other one, so they always look alike. */
  public UUID add(Practice by, String name, boolean waits) {
    return add(by, name, "Dubbo", PHONE, waits);
  }

  /** What an entry that waits can never have, because everything refuses it. */
  public enum Use {
    ADDRESS,
    SENDING,
    STATUS
  }

  /**
   * As if a mistake in the program had allowed it.
   *
   * @param request one for this entry
   */
  public void use(Use use, UUID entry, UUID request) {
    var change =
        switch (use) {
          case ADDRESS ->
              """
              INSERT INTO transfers.directory_address (entry_id, address, confirmed_on)
              VALUES ('%s', 'a@old.example', DATE '2026-12-24')\
              """
                  .formatted(entry);
          case SENDING ->
              """
              INSERT INTO transfers.request_sending (grant_id, request_id, entry_id, address, mark,
                is_urgent, sent_at, practice_id)
              SELECT gen_random_uuid(), id, '%s', 'a@old.example', gen_random_uuid(), false, now(),
                practice_id FROM transfers.request WHERE id = '%s'\
              """
                  .formatted(entry, request);
          case STATUS ->
              """
              UPDATE transfers.request SET status = 'SENT', sent_to = 'a@old.example',
                sent_mark = gen_random_uuid() WHERE id = '%s'\
              """
                  .formatted(request);
        };
    helper.asAdministrator(
        "SET session_replication_role = replica; "
            + change
            + "; SET session_replication_role = DEFAULT");
  }

  /**
   * @param staying only for SAME. The person says then that both are one Old Practice
   */
  public static Response decide(
      String session, UUID entry, String decision, UUID staying, UUID... shown) {
    var body = new HashMap<String, Object>();
    body.put("pressedBy", SignInHelper.EMAIL);
    body.put("decision", decision);
    body.put("shown", List.of(shown));
    if (staying != null) {
      body.put("staying", staying);
      body.put("onePlace", true);
    }
    return postIn(session, "/api/staff/directory/waiting/%s/decision".formatted(entry), body);
  }

  /** What everybody holds who decides about an entry, sends to it or chooses it. */
  public static String holding(UUID entry) {
    return "SELECT pg_advisory_xact_lock(hashtextextended('filesacross directory entry %s', 0))"
        .formatted(entry);
  }

  /** What was decided, as it stands in the table. */
  public String stateOf(UUID entry) {
    return helper
        .asAdministrator(
            """
            SELECT CASE WHEN is_rejected THEN 'REJECTED' WHEN same_as IS NOT NULL
              THEN 'SAME ' || same_as WHEN needs_approval THEN 'WAITS' ELSE 'NORMAL' END
            FROM transfers.directory_entry WHERE id = '%s'\
            """
                .formatted(entry))
        .getFirst();
  }
}
