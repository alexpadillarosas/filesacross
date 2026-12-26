package com.filesacross.transfers.directory;

import com.filesacross.core.checks.ListingAddress;
import com.filesacross.core.signin.EmailAddress;
import java.util.ArrayList;
import java.util.List;

/**
 * What came of a call to an Old Practice, as it is saved.
 *
 * @param listing the web page where the caller found the number
 * @param email the address that the Old Practice gave
 */
public record NewCall(String listing, String email) {

  /**
   * The same, as somebody typed it. The texts can be null.
   *
   * @param called whether they say that they called the number of the entry
   */
  public record Typed(boolean called, String listing, String email) {}

  /** Either the call, or everything that is missing. */
  record Checked(NewCall call, List<WrongEntryCall> wrong) {}

  static Checked check(Typed typed) {
    var listing = ListingAddress.of(typed.listing()).map(ListingAddress::value);
    var email = EmailAddress.of(typed.email()).map(EmailAddress::value);
    var wrong = new ArrayList<WrongEntryCall>();
    if (!typed.called()) {
      wrong.add(WrongEntryCall.CALL_MISSING);
    }
    if (listing.isEmpty()) {
      wrong.add(WrongEntryCall.LISTING_WRONG);
    }
    if (email.isEmpty()) {
      wrong.add(WrongEntryCall.EMAIL_WRONG);
    }
    return wrong.isEmpty()
        ? new Checked(new NewCall(listing.orElseThrow(), email.orElseThrow()), List.of())
        : new Checked(null, List.copyOf(wrong));
  }
}
