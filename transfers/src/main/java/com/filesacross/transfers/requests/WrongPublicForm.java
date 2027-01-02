package com.filesacross.transfers.requests;

/**
 * Something that must be corrected in the form of a public page. It says where and what, and never
 * what was typed.
 *
 * @param place of the Old Practice in the list, from 0, or null for everything else
 */
public record WrongPublicForm(FormField field, FormFault fault, Integer place) {

  /** In the order of the page. */
  public enum FormField {
    NAME,
    DATE_OF_BIRTH,
    PREVIOUS_NAME,
    EMAIL,
    PHONE,
    /** The last two together, when somebody else signs. */
    CONTACT,
    SIGNER_NAME,
    SIGNER_EMAIL,
    SIGNER_PHONE,
    AUTHORITY,
    AUTHORITY_WORDS,
    /** All of them together. */
    OLD_PRACTICES,
    OLD_PRACTICE,
    OLD_PRACTICE_NAME,
    OLD_PRACTICE_SUBURB,
    HELPER
  }

  public enum FormFault {
    MISSING,
    TOO_LONG,
    /** It seems to hold the number of a document, or another long one. */
    LIKE_NUMBER,
    /** Signs that no name has. */
    OTHER_SIGNS,
    LIKE_ADDRESS,
    LIKE_SENTENCE,
    /** No such day, or no complete email address or phone number. */
    WRONG,
    IN_FUTURE,
    TWICE,
    TOO_MANY
  }

  static WrongPublicForm of(FormField field, FormFault fault) {
    return new WrongPublicForm(field, fault, null);
  }
}
