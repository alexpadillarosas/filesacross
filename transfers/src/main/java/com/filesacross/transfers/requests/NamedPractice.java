package com.filesacross.transfers.requests;

import com.filesacross.core.details.AustralianState;
import com.filesacross.transfers.directory.DirectoryEntry;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * An Old Practice as the form names it: an entry of the Directory, or what somebody typed on a
 * public page because they didn't find it. Nothing ever connects the two by itself, even when the
 * words are the same. Staff do that.
 *
 * @param id of the entry, or the same each time for the same form and place, because the
 *     fingerprint of the form holds it
 * @param state null when it was typed
 */
public record NamedPractice(UUID id, String name, String suburb, AustralianState state) {

  /** Whether there are only words. */
  boolean isTyped() {
    return state == null;
  }

  static NamedPractice of(DirectoryEntry entry) {
    return new NamedPractice(entry.id(), entry.name(), entry.suburb(), entry.state());
  }

  /**
   * @param form its own ID
   * @param place among the Old Practices of that form
   */
  static NamedPractice typed(UUID form, int place, String name, String suburb) {
    var id = UUID.nameUUIDFromBytes((form + " " + place).getBytes(StandardCharsets.UTF_8));
    return new NamedPractice(id, name, suburb, null);
  }
}
