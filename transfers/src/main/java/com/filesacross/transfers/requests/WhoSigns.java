package com.filesacross.transfers.requests;

import com.filesacross.core.names.Pasted;
import com.filesacross.core.names.TypedName;
import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.core.signin.EmailAddress;
import java.sql.Connection;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.Set;
import java.util.TreeSet;

/**
 * Who signs the form, as the visitor said it on the form itself. It is a part of what is signed.
 */
public sealed interface WhoSigns {

  /**
   * @param helper the name of whoever helps the Patient, who signs all the same. Null for nobody
   */
  record Patient(String helper) implements WhoSigns {}

  /**
   * Somebody signs for the Patient, in their own name.
   *
   * @param email or null when there is a phone number
   * @param phone as it is dialled within Australia, or null when there is an email address
   * @param words only for {@link Authority#OTHER}, or else null
   */
  record SomeoneElse(String name, String email, String phone, Authority authority, String words)
      implements WhoSigns {}

  Patient ALONE = new Patient(null);

  default SignedBy kind() {
    return switch (this) {
      case Patient(var helper) -> helper == null ? SignedBy.PATIENT : SignedBy.PATIENT_WITH_HELP;
      case SomeoneElse _ -> SignedBy.SOMEONE_ELSE;
    };
  }

  /** As somebody typed it. Each text can be null. */
  record TypedSigner(String name, String email, String phone, Authority authority, String words) {}

  /**
   * @param helper or null for none. Empty when somebody helps who isn't named yet
   * @param signer or null when the Patient signs
   */
  record Typed(String helper, TypedSigner signer) {

    public static final Typed NOTHING = new Typed(null, null);
  }

  /** Either who signs, or everything that is wrong with it. */
  record Checked(WhoSigns who, Set<WrongSigner> wrong) {}

  static Checked check(Connection connection, Typed typed) throws SQLException {
    var wrong = new TreeSet<WrongSigner>();
    var who =
        typed.signer() == null
            ? patient(connection, typed.helper(), wrong)
            : someoneElse(connection, typed.signer(), wrong);
    return new Checked(wrong.isEmpty() ? who : null, wrong);
  }

  private static WhoSigns patient(Connection connection, String typed, Set<WrongSigner> wrong)
      throws SQLException {
    if (typed == null) {
      return ALONE;
    }
    var helper =
        text(
            connection,
            typed,
            WrongSigner.HELPER_MISSING,
            WrongSigner.HELPER_TOO_LONG,
            WrongSigner.HELPER_LIKE_NUMBER,
            wrong);
    if (hasOtherSigns(helper)) {
      wrong.add(WrongSigner.HELPER_OTHER_SIGNS);
    }
    return new Patient(helper);
  }

  private static WhoSigns someoneElse(
      Connection connection, TypedSigner typed, Set<WrongSigner> wrong) throws SQLException {
    var name =
        text(
            connection,
            typed.name(),
            WrongSigner.NAME_MISSING,
            WrongSigner.NAME_TOO_LONG,
            WrongSigner.NAME_LIKE_NUMBER,
            wrong);
    if (hasOtherSigns(name)) {
      wrong.add(WrongSigner.NAME_OTHER_SIGNS);
    }
    var email = EmailAddress.of(typed.email()).map(EmailAddress::value).orElse(null);
    if (email == null && !Pasted.isBlank(typed.email())) {
      wrong.add(WrongSigner.EMAIL_WRONG);
    }
    var phone = PhoneNumber.of(typed.phone()).map(PhoneNumber::digits).orElse(null);
    if (phone == null && !Pasted.isBlank(typed.phone())) {
      wrong.add(WrongSigner.PHONE_WRONG);
    }
    if (Pasted.isBlank(typed.email()) && Pasted.isBlank(typed.phone())) {
      wrong.add(WrongSigner.CONTACT_MISSING);
    }
    if (typed.authority() == null) {
      wrong.add(WrongSigner.AUTHORITY_MISSING);
    }
    var words =
        typed.authority() == Authority.OTHER
            ? text(
                connection,
                typed.words(),
                WrongSigner.AUTHORITY_WORDS_MISSING,
                WrongSigner.AUTHORITY_WORDS_TOO_LONG,
                WrongSigner.AUTHORITY_WORDS_LIKE_NUMBER,
                wrong)
            : null;
    return new SomeoneElse(name, email, phone, typed.authority(), words);
  }

  private static String text(
      Connection connection,
      String typed,
      WrongSigner missing,
      WrongSigner tooLong,
      WrongSigner likeNumber,
      Set<WrongSigner> wrong)
      throws SQLException {
    var text = TypedName.clean(typed);
    if (TypedName.isMissing(text)) {
      wrong.add(missing);
    } else if (PatientDetails.isTooLong(connection, text)) {
      wrong.add(tooLong);
    } else if (DocumentNumber.isIn(text)) {
      wrong.add(likeNumber);
    }
    return text;
  }

  /**
   * Those that no name has. Without them, it is harder to type a sentence or an address that reads
   * as if it were ours. A full stop is in many names, such as St. John.
   */
  static boolean hasOtherSigns(String name) {
    return plain(name).codePoints().anyMatch(sign -> "@:;!?/".indexOf(sign) >= 0);
  }

  /** With signs of another width as plain ones. */
  static String plain(String name) {
    return Normalizer.normalize(name, Normalizer.Form.NFKC);
  }
}
