package com.filesacross.core.pages;

import com.filesacross.core.gate.PracticeState;
import com.filesacross.core.identity.Identity;
import java.time.Instant;
import java.util.List;

/**
 * The public page of a practice, as its Practice Admin or the Super Admin sees it.
 *
 * @param isOpenHere whether this server has public pages at all
 * @param version goes up with each switch. 0 when it was never on
 * @param addresses all that lead to it, the newest first. Empty when it was never on
 * @param practice whether the practice allows the page at this moment, and why not
 * @param now the name and number as they are
 * @param lastChecked those that visitors see, or null when nobody ever checked them
 * @param proposal an address that is free at this moment, or null without a checked name
 */
public record PublicPageOverview(
    boolean isOpenHere,
    boolean isOn,
    int version,
    List<Address> addresses,
    PracticeState practice,
    Identity now,
    Identity lastChecked,
    String proposal) {

  /**
   * @param isByPractice whether the practice chose it, and not the Super Admin
   */
  public record Address(String address, Instant addedAt, boolean isByPractice) {}
}
