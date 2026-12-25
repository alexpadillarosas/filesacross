package com.filesacross.core.details;

import com.filesacross.core.access.AccessCodes;
import com.filesacross.core.email.EmailState;
import com.filesacross.core.history.Detail.OfPractice;
import com.filesacross.core.identity.Standing;
import com.filesacross.core.practices.Abn;
import com.filesacross.core.signin.Palette;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Everything that a practice says about itself, as it is now.
 *
 * @param version of the details without the Reply Inbox, which whoever saves them must name
 * @param inbox the Reply Inbox in use, or null while none was ever confirmed
 * @param newInbox one that waits for its code, or null
 * @param standing what its checks say about it
 */
public record PracticeOverview(
    Abn abn, int version, Details details, Inbox inbox, NewInbox newInbox, Standing standing) {

  /**
   * Each one can be null, except the name.
   *
   * @param colour for the pages that others see
   * @param palette for the screens of its own people who never chose one. Never on the checklist
   */
  public record Details(
      String name,
      String phone,
      String software,
      String colour,
      AustralianState state,
      String timeZone,
      Palette palette) {}

  public record Inbox(UUID id, String address) {}

  /**
   * @param codesSent how often a code was asked for
   * @param emailState of the newest code, or null when nothing is left of that email
   */
  public record NewInbox(
      UUID id, String address, int codesSent, AccessCodes.Status code, EmailState emailState) {}

  /** The checklist. A Reply Inbox that waits for its code is still missing. */
  public List<OfPractice> missing() {
    var missing = new ArrayList<OfPractice>();
    addWhenNull(missing, OfPractice.PHONE, details.phone());
    addWhenNull(missing, OfPractice.REPLY_INBOX, inbox);
    addWhenNull(missing, OfPractice.SOFTWARE, details.software());
    addWhenNull(missing, OfPractice.STATE, details.state());
    addWhenNull(missing, OfPractice.TIME_ZONE, details.timeZone());
    addWhenNull(missing, OfPractice.COLOUR, details.colour());
    return List.copyOf(missing);
  }

  private static void addWhenNull(List<OfPractice> missing, OfPractice what, Object value) {
    if (value == null) {
      missing.add(what);
    }
  }

  /** What the person sees as the Reply Inbox: the one that waits, or else the one in use. */
  UUID shownInbox() {
    return newInbox != null ? newInbox.id() : inbox == null ? null : inbox.id();
  }

  String shownAddress() {
    return newInbox != null ? newInbox.address() : inbox == null ? null : inbox.address();
  }
}
