package com.filesacross.core.identity;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * The details of a practice that its checks belong to (FR-1). Those that the practice has now can
 * be incomplete, and those that were checked never are.
 *
 * @param phone null while there is none
 * @param replyInbox the address in use, or null while none was ever confirmed
 */
public record Identity(String name, String abn, String phone, String replyInbox) {

  public enum Part {
    NAME,
    ABN,
    PHONE,
    REPLY_INBOX
  }

  List<Part> differencesTo(Identity other) {
    var parts = new ArrayList<Part>();
    addWhenDifferent(parts, Part.NAME, name, other.name);
    addWhenDifferent(parts, Part.ABN, abn, other.abn);
    addWhenDifferent(parts, Part.PHONE, phone, other.phone);
    addWhenDifferent(parts, Part.REPLY_INBOX, replyInbox, other.replyInbox);
    return List.copyOf(parts);
  }

  private static void addWhenDifferent(List<Part> parts, Part part, String one, String other) {
    if (!Objects.equals(one, other)) {
      parts.add(part);
    }
  }
}
