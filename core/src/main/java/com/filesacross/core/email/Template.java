package com.filesacross.core.email;

import com.filesacross.core.gate.Action;
import java.util.EnumSet;
import java.util.Set;

/**
 * Every kind of email that the product sends, with who reads it and what it may hold (AD-9). The
 * words are in en-AU.properties, or in a file of the module (see {@link Letter.Words}). A test
 * finds each one by itself.
 */
public enum Template {
  /** To an address that nobody has confirmed, so it doesn't hold the name that somebody typed. */
  INVITATION(
      Audience.PEOPLE_OF_A_PRACTICE,
      Action.EMAIL_INVITATION,
      EnumSet.of(Field.ROLE, Field.PRACTICE_NAME, Field.DAYS, Field.LINK)),
  /**
   * To an address that nobody has confirmed, so it may be wrong. It holds nothing that somebody
   * typed, not even the name of the practice, which nobody has checked (AD-9).
   */
  REPLY_INBOX_CODE(
      Audience.PEOPLE_OF_A_PRACTICE,
      Action.EMAIL_REPLY_INBOX_CODE,
      EnumSet.of(Field.MINUTES, Field.CODE)),
  /** A checked practice has other details now, so it can't send until it is checked again. */
  PRACTICE_CHANGED(
      Audience.SUPER_ADMIN, Action.EMAIL_PRACTICE_CHANGED, EnumSet.of(Field.PRACTICE_NAME)),
  /** Nobody has decided about it for some time. Why it is suspended is only on the screen. */
  PRACTICE_STILL_SUSPENDED(
      Audience.SUPER_ADMIN,
      Action.EMAIL_PRACTICE_STILL_SUSPENDED,
      EnumSet.of(Field.PRACTICE_NAME, Field.DAYS)),
  /** A stored file isn't what it was. Its ID says nothing about whom it concerns. */
  FILE_CHANGED(Audience.SUPER_ADMIN, Action.EMAIL_FILE_CHANGED, EnumSet.of(Field.FILE)),
  /** Files wait too long for a check, over all practices. It says only how many, and for what. */
  SCANS_LATE(Audience.SUPER_ADMIN, Action.EMAIL_SCANS_LATE, EnumSet.of(Field.LATE_FILES)),
  /** Its time to be sent is nearly over. It names the request, and nobody whom it is about. */
  REQUEST_ENDS_SOON(
      Audience.REPLY_INBOX,
      Action.EMAIL_REQUEST_ENDS_SOON,
      EnumSet.of(Field.REFERENCE, Field.DATE)),
  /** The time of a link that was sent is nearly over. As above. */
  LINK_ENDS_SOON(
      Audience.REPLY_INBOX, Action.EMAIL_LINK_ENDS_SOON, EnumSet.of(Field.REFERENCE, Field.DATE)),
  /** What was answered stands only on the screen, and so do the words of whoever answered. */
  REQUEST_ANSWERED(
      Audience.REPLY_INBOX, Action.EMAIL_REQUEST_ANSWERED, EnumSet.of(Field.REFERENCE)),
  /**
   * To another business, with a link for files. As the next one, it has the name of the practice as
   * the sender, and its reply address. The module that sends them brings the words, because core
   * knows no trade.
   */
  REQUEST(
      Audience.OUTSIDER,
      Action.EMAIL_REQUEST,
      EnumSet.of(
          Field.PRACTICE_NAME,
          Field.PHONE,
          Field.REFERENCE,
          Field.URGENT,
          Field.USB,
          Field.SO_FAR,
          Field.UPLOAD_LINK)),
  /** To the same business, while it hasn't answered. It has the same link again. */
  REQUEST_REMINDER(
      Audience.OUTSIDER,
      Action.EMAIL_REQUEST_REMINDER,
      EnumSet.of(
          Field.PRACTICE_NAME,
          Field.PHONE,
          Field.REFERENCE,
          Field.URGENT,
          Field.USB,
          Field.SO_FAR,
          Field.UPLOAD_LINK)),
  /**
   * To the same business, when what it was asked for isn't wanted any more. It doesn't say why, and
   * has no link.
   */
  REQUEST_ENDED(
      Audience.OUTSIDER,
      Action.EMAIL_REQUEST_ENDED,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.REFERENCE)),
  /**
   * To the same business, which must say whether what it sent goes on without some files. As the
   * four below, it says nothing about the files, and has no link.
   */
  FILES_NEED_ANSWER(
      Audience.OUTSIDER,
      Action.EMAIL_ABOUT_UPLOADS,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.REFERENCE)),
  /** To the same, when none of its files was accepted. */
  FILES_NOT_ACCEPTED(
      Audience.OUTSIDER,
      Action.EMAIL_ABOUT_UPLOADS,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.REFERENCE)),
  /** To the same, when they were deleted: without an answer, or because no check ended. */
  FILES_DELETED(
      Audience.OUTSIDER,
      Action.EMAIL_ABOUT_UPLOADS,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.REFERENCE, Field.ARRIVED_BEFORE)),
  /**
   * To the same, when they were deleted after the time of its link, for whichever reason. Nobody
   * can send them again, so only the phone number helps.
   */
  FILES_GONE(
      Audience.OUTSIDER,
      Action.EMAIL_ABOUT_UPLOADS,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.REFERENCE, Field.ARRIVED_BEFORE)),
  /** To the same, when the checks take long. */
  CHECK_DELAYED(
      Audience.OUTSIDER,
      Action.EMAIL_ABOUT_UPLOADS,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.REFERENCE)),
  /**
   * To the same business, once the practice has all that it sent. It is the receipt, so it says
   * everything that counts, and has no link. It names neither a file nor whoever sent them.
   */
  SENDING_RECEIPT(Audience.OUTSIDER, Action.EMAIL_SENDING_RECEIPT, receiptFields()),
  /**
   * The same when its sender left files out. Two, because the words have no conditions. It says
   * until when a missing one can be added, and still has no link: its words are stored as evidence.
   */
  SENDING_RECEIPT_INCOMPLETE(
      Audience.OUTSIDER, Action.EMAIL_SENDING_RECEIPT, incompleteReceiptFields()),
  /** The same as CHECK_DELAYED for the practice that waits for the files. */
  CHECK_DELAYED_FOR_PRACTICE(
      Audience.REPLY_INBOX, Action.EMAIL_ABOUT_UPLOADS, EnumSet.of(Field.REFERENCE)),
  /**
   * To the same business, which asked for it on the page that the link opens. It comes from us and
   * not from the practice, and says no more than it needs.
   */
  UPLOAD_CODE(
      Audience.OUTSIDER,
      Action.EMAIL_LINK_CODE,
      EnumSet.of(Field.REFERENCE, Field.MINUTES, Field.CODE)),
  /**
   * Somebody wants to replace an address in a list that all practices share, and a second person of
   * the practice must decide. It says neither whose address nor who wants it.
   */
  CHANGE_WAITS(Audience.REPLY_INBOX, Action.EMAIL_CHANGE_REMINDER, EnumSet.noneOf(Field.class)),
  /** The same for the Super Admin, who can always decide. */
  CHANGE_WAITS_FOR_SUPER_ADMIN(
      Audience.SUPER_ADMIN, Action.EMAIL_CHANGE_REMINDER, EnumSet.noneOf(Field.class)),
  /**
   * To the address that was replaced, from us. It doesn't say by which one, and names no practice,
   * because the mailbox can belong to somebody else by now.
   */
  ADDRESS_REPLACED(
      Audience.OUTSIDER, Action.EMAIL_ADDRESS_REPLACED, EnumSet.of(Field.BUSINESS_NAME)),
  /** To whoever was reset. Of all the emails about a reset, only this one has a link. */
  SIGN_IN_RESET(
      Audience.PEOPLE_OF_A_PRACTICE,
      Action.EMAIL_ABOUT_SIGN_IN,
      EnumSet.of(Field.PRACTICE_NAME, Field.HOURS, Field.LINK)),
  /** To the other Practice Admins. It doesn't name the person, because somebody typed that name. */
  COLLEAGUE_RESET(
      Audience.PEOPLE_OF_A_PRACTICE,
      Action.EMAIL_ABOUT_SIGN_IN,
      EnumSet.of(Field.ROLE, Field.RESET_BY, Field.PRACTICE_NAME)),
  /** The private command shows the link in its terminal, so this email only says what happened. */
  SUPER_ADMIN_RESET(
      Audience.ACCOUNT_HOLDER, Action.EMAIL_ABOUT_SIGN_IN, EnumSet.noneOf(Field.class)),
  PASSWORD_CHANGED(Audience.ACCOUNT_HOLDER, Action.EMAIL_ABOUT_SIGN_IN, EnumSet.of(Field.HELP)),
  /** Only the Super Admin has passkeys, as in the next ones. */
  PASSKEY_ADDED(Audience.ACCOUNT_HOLDER, Action.EMAIL_ABOUT_SIGN_IN, EnumSet.noneOf(Field.class)),
  PASSKEY_REMOVED(Audience.ACCOUNT_HOLDER, Action.EMAIL_ABOUT_SIGN_IN, EnumSet.noneOf(Field.class)),
  /** The password and everything else of the old way are gone. */
  PASSKEYS_COMPLETE(
      Audience.ACCOUNT_HOLDER, Action.EMAIL_ABOUT_SIGN_IN, EnumSet.noneOf(Field.class)),
  /** A device used one with an old counter, so another one may have the same key. */
  PASSKEY_COPIED(Audience.ACCOUNT_HOLDER, Action.EMAIL_ABOUT_SIGN_IN, EnumSet.noneOf(Field.class)),
  /**
   * To whoever signs a form, from the practice. It says neither whom the form is about nor to whom
   * it goes. The module that sends it brings the words.
   */
  FORM_TO_SIGN(
      Audience.SIGNER,
      Action.EMAIL_FORM_TO_SIGN,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.DATE, Field.FORM_LINK)),
  /**
   * To the practice, once it has files. It says only for which request, and until when they stay.
   * What is in them, from whom they are and how many there are is only behind the sign-in.
   */
  RECORD_ARRIVED(
      Audience.REPLY_INBOX, Action.EMAIL_RECORD_ARRIVED, EnumSet.of(Field.REFERENCE, Field.DATE)),
  /**
   * To whoever fills in the form on a public page, to confirm the address. It comes from us, and
   * anybody can have it sent to anybody, so it holds nothing that was typed.
   */
  PAGE_CODE(
      Audience.PAGE_VISITOR,
      Action.SEND_PAGE_CODE,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.MINUTES, Field.CODE)),
  /**
   * To the same, from the practice, once that form is signed. It has no Reference, because nobody
   * has looked at the form. The module that sends it brings the words.
   */
  PAGE_FORM_SIGNED(
      Audience.PAGE_VISITOR,
      Action.SEND_PAGE_FORM_SIGNED,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE)),
  /**
   * To the business that sent files, once the practice confirmed that they are the right ones. It
   * is a receipt, so it says everything that counts, and has no link. It doesn't say who confirmed.
   */
  DELIVERY_RECEIPT(
      Audience.OUTSIDER,
      Action.EMAIL_ABOUT_RECORDS,
      EnumSet.of(
          Field.PRACTICE_NAME,
          Field.REFERENCE,
          Field.NUMBER_OF_FILES,
          Field.BLOCKED_FILES,
          Field.CONFIRMED_AT)),
  /** The same for the practice. */
  DELIVERY_RECEIPT_COPY(
      Audience.REPLY_INBOX,
      Action.EMAIL_ABOUT_RECORDS,
      EnumSet.of(Field.REFERENCE, Field.NUMBER_OF_FILES, Field.BLOCKED_FILES, Field.CONFIRMED_AT)),
  /** Nobody has confirmed them, and they are deleted soon. It says only for which request. */
  FILES_DELETED_SOON(
      Audience.REPLY_INBOX, Action.EMAIL_ABOUT_RECORDS, EnumSet.of(Field.REFERENCE, Field.DATE)),
  /**
   * To whoever a request is about, or who signed for that person, from the practice: the request
   * has left. As the three below, it never says more than that there is a request at this practice:
   * no Reference, no name, no day, no reason, no link, and not to whom it went. The module that
   * sends them brings the words.
   */
  PERSON_SENT(Audience.PRIVATE_PERSON, Action.EMAIL_PRIVATE_PERSON, personFields()),
  /** To the same: what was asked for is here. */
  PERSON_ARRIVED(Audience.PRIVATE_PERSON, Action.EMAIL_PRIVATE_PERSON, personFields()),
  /** To the same: there is a problem, and they should phone the practice. It doesn't say which. */
  PERSON_PROBLEM(Audience.PRIVATE_PERSON, Action.EMAIL_PRIVATE_PERSON, personFields()),
  /** To the same: the request was withdrawn. */
  PERSON_WITHDRAWN(Audience.PRIVATE_PERSON, Action.EMAIL_PRIVATE_PERSON, personFields()),
  /**
   * To the business that sent files, when the practice says that some may belong to somebody else.
   * As the two below, it has no link, and says neither which files, how many, nor whose they are.
   */
  FILES_BLOCKED(
      Audience.OUTSIDER,
      Action.EMAIL_FILES_BLOCKED,
      EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.REFERENCE, Field.WHAT_NOW)),
  /** The same for the practice, which must delete its own copies. */
  FILES_BLOCKED_FOR_PRACTICE(
      Audience.REPLY_INBOX, Action.EMAIL_FILES_BLOCKED, EnumSet.of(Field.REFERENCE)),
  FILES_BLOCKED_FOR_SUPER_ADMIN(
      Audience.SUPER_ADMIN, Action.EMAIL_FILES_BLOCKED_TO_SUPER_ADMIN, EnumSet.of(Field.REFERENCE));

  private final Audience audience;
  private final Action action;
  private final Set<Field> fields;
  private final Field secret;

  Template(Audience audience, Action action, Set<Field> fields) {
    if (!fields.stream().allMatch(field -> field.isFor(audience))) {
      throw new IllegalArgumentException("These readers may not see every field");
    }
    this.audience = audience;
    this.action = action;
    this.fields = Set.copyOf(fields);
    var secrets = fields.stream().filter(Field::isSecret).toList();
    if (secrets.size() > 1) {
      throw new IllegalArgumentException("An email holds one link or one code at most");
    }
    this.secret = secrets.isEmpty() ? null : secrets.getFirst();
  }

  private static Set<Field> receiptFields() {
    return EnumSet.of(
        Field.BUSINESS_NAME,
        Field.PRACTICE_NAME,
        Field.PHONE,
        Field.REFERENCE,
        Field.SENT_AT,
        Field.NUMBER_OF_FILES);
  }

  private static Set<Field> incompleteReceiptFields() {
    var fields = EnumSet.copyOf(receiptFields());
    fields.add(Field.UNTIL);
    return fields;
  }

  private static Set<Field> personFields() {
    return EnumSet.of(Field.PRACTICE_NAME, Field.PHONE, Field.WHICH);
  }

  public Audience audience() {
    return audience;
  }

  /**
   * Whether the practice is shown as its sender and gets the replies. Such an email also leaves as
   * HTML.
   */
  boolean isFromPractice() {
    return switch (this) {
      case REQUEST,
          REQUEST_REMINDER,
          REQUEST_ENDED,
          FILES_NEED_ANSWER,
          FILES_NOT_ACCEPTED,
          FILES_DELETED,
          FILES_GONE,
          CHECK_DELAYED,
          SENDING_RECEIPT,
          SENDING_RECEIPT_INCOMPLETE,
          FORM_TO_SIGN,
          PAGE_FORM_SIGNED,
          DELIVERY_RECEIPT,
          PERSON_SENT,
          PERSON_ARRIVED,
          PERSON_PROBLEM,
          PERSON_WITHDRAWN,
          FILES_BLOCKED ->
          true;
      default -> false;
    };
  }

  /** What the gate is asked before each one is sent. */
  public Action action() {
    return action;
  }

  public Set<Field> fields() {
    return fields;
  }

  /** The one that is encrypted while the email waits, or null when it holds none. */
  Field secret() {
    return secret;
  }
}
