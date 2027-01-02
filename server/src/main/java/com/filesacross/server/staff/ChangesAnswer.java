package com.filesacross.server.staff;

import com.filesacross.core.history.HistoryEvent;
import com.filesacross.core.history.PracticeChange;
import com.filesacross.core.history.PracticeChange.By;
import com.filesacross.core.history.PracticeChange.What;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.eclipse.microprofile.openapi.annotations.media.Schema;

/**
 * What was changed in a practice, for its Practice Admin.
 *
 * @param changes the newest first, at most 50
 * @param more whether there are older ones, which stay stored
 */
@Schema(
    name = "PracticeChanges",
    requiredProperties = {"changes", "more"})
public record ChangesAnswer(List<ChangeAnswer> changes, boolean more) {

  /** The kinds of changes that the two pages show. */
  public enum ChangeKind {
    PRACTICE_DETAILS_CHANGED,
    REPLY_INBOX_CHANGED,
    REPLY_INBOX_WITHDRAWN,
    REPLY_INBOX_CONFIRMED,
    CODE_SENT_AGAIN,
    PRACTICE_CHECKS_ENDED,
    PUBLIC_PAGE_SWITCHED_ON,
    PUBLIC_PAGE_SWITCHED_OFF,
    PUBLIC_PAGE_ADDRESS_ADDED,
    INVITATION_SENT,
    INVITATION_SENT_AGAIN,
    EMAIL_CHANGED,
    INVITATION_CANCELLED,
    INVITATION_ACCEPTED,
    ROLE_CHANGED,
    PERSON_REMOVED,
    SIGN_IN_RESET,
    RESET_LINK_SENT_AGAIN,
    RESET_CALL_RECORDED;

    static ChangeKind of(HistoryEvent event) {
      return valueOf(event.name());
    }
  }

  /**
   * @param by who it was. For FilesAcross it never says more
   * @param name of the person of the practice who did it, or the email of somebody without one
   * @param about the person that it is about, as above. Missing for the practice itself
   * @param values what changed, when that is known
   */
  @Schema(
      name = "PracticeChange",
      requiredProperties = {"id", "kind", "at", "by", "values"})
  public record ChangeAnswer(
      UUID id,
      ChangeKind kind,
      Instant at,
      By by,
      String name,
      String about,
      List<ValueAnswer> values) {}

  /**
   * @param before missing when there was none
   * @param after missing when there is none any more
   */
  @Schema(
      name = "ChangedValue",
      requiredProperties = {"what"})
  public record ValueAnswer(What what, String before, String after) {}

  static ChangesAnswer of(PracticeChange.Newest newest) {
    return new ChangesAnswer(
        newest.changes().stream()
            .map(change ->
                new ChangeAnswer(
                    change.id(),
                    ChangeKind.of(change.type()),
                    change.at(),
                    change.by(),
                    change.byName(),
                    change.about(),
                    change.values().stream()
                        .map(value -> new ValueAnswer(value.what(), value.before(), value.after()))
                        .toList()))
            .toList(),
        newest.isMoreLeft());
  }
}
