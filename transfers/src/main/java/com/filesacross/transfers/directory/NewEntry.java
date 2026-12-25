package com.filesacross.transfers.directory;

import com.filesacross.core.checks.ListingAddress;
import com.filesacross.core.details.AustralianState;
import com.filesacross.core.names.Pasted;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.core.signin.EmailAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * The details of an entry, as they are saved.
 *
 * @param email or null
 */
public record NewEntry(
    String name, String suburb, AustralianState state, String phone, String listing, String email) {

  /** The same, as somebody typed it. Everything can be null. */
  public record Typed(
      String name,
      String suburb,
      AustralianState state,
      String phone,
      String listing,
      String email) {}

  /** Either the details with the words to compare, or everything that is wrong with them. */
  record Checked(NewEntry entry, Likeness likeness, List<WrongEntry> wrong) {}

  static Checked check(Connection connection, Typed typed) throws SQLException {
    var wrong = new ArrayList<WrongEntry>();
    var name = TypedName.clean(typed.name());
    addWhen(TypedName.isMissing(name), wrong, WrongEntry.NAME_MISSING);
    var nameWords = TypedName.isTooLong(name) ? name : DirectoryRows.wordsOf(connection, name);
    // A single sign can stand for several words.
    addWhen(TypedName.isTooLong(nameWords), wrong, WrongEntry.NAME_TOO_LONG);
    var suburb = TypedName.clean(typed.suburb());
    addWhen(TypedName.isMissing(suburb), wrong, WrongEntry.SUBURB_MISSING);
    var suburbWords =
        TypedName.isTooLong(suburb) ? suburb : DirectoryRows.wordsOf(connection, suburb);
    // A single sign can stand for several words.
    addWhen(TypedName.isTooLong(suburbWords), wrong, WrongEntry.SUBURB_TOO_LONG);
    addWhen(typed.state() == null, wrong, WrongEntry.STATE_MISSING);
    var phone = PhoneNumber.of(typed.phone()).map(PhoneNumber::digits);
    addWhen(phone.isEmpty(), wrong, WrongEntry.PHONE_WRONG);
    var listing = ListingAddress.of(typed.listing()).map(ListingAddress::value);
    addWhen(listing.isEmpty(), wrong, WrongEntry.LISTING_WRONG);
    var email = EmailAddress.of(typed.email()).map(EmailAddress::value);
    addWhen(email.isEmpty() && !Pasted.isBlank(typed.email()), wrong, WrongEntry.EMAIL_WRONG);
    return wrong.isEmpty()
        ? new Checked(
            new NewEntry(
                name,
                suburb,
                typed.state(),
                phone.orElseThrow(),
                listing.orElseThrow(),
                email.orElse(null)),
            Likeness.of(nameWords, suburbWords),
            List.of())
        : new Checked(null, null, List.copyOf(wrong));
  }

  private static void addWhen(boolean isWrong, List<WrongEntry> wrong, WrongEntry field) {
    if (isWrong) {
      wrong.add(field);
    }
  }
}
