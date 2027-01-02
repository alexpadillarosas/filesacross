package com.filesacross.server.web;

/** The stable error codes. The apps own the wording, so a code never changes its meaning. */
public enum ProblemCode {
  BAD_REQUEST(400, "bad-request"),
  NOT_SIGNED_IN(401, "not-signed-in"),
  NOT_ALLOWED(403, "not-allowed"),
  /**
   * The Super Admin doesn't act in the practice of this tab any more, and nothing was changed. Also
   * for an entry of another session: the answer never says which.
   */
  HELP_ENDED(403, "help-ended"),
  PRACTICE_SUSPENDED(403, "practice-suspended"),
  /** The practice has the product of this action switched off. */
  PRODUCT_OFF(403, "product-off"),
  /** Nobody confirmed yet that the practice is genuine, so it can't send Requests. */
  PRACTICE_NOT_CHECKED(403, "practice-not-checked"),
  /** A form that a visitor opened, who can't know yet what is the matter with the practice. */
  NOT_POSSIBLE_NOW(403, "not-possible-now"),
  SIGN_IN_REFUSED(403, "sign-in-refused"),
  LINK_REFUSED(403, "link-refused"),
  ORIGIN_NOT_ALLOWED(403, "origin-not-allowed"),
  NOT_FOUND(404, "not-found"),
  METHOD_NOT_ALLOWED(405, "method-not-allowed"),
  TOO_LARGE(413, "too-large"),
  UNSUPPORTED_MEDIA_TYPE(415, "unsupported-media-type"),
  PASSWORD_TOO_SHORT(422, "password-too-short"),
  PASSWORD_TOO_LONG(422, "password-too-long"),
  /** The new one is the present one. */
  PASSWORD_SAME(422, "password-same"),
  WRONG_CODE(422, "wrong-code"),
  NAME_MISSING(422, "name-missing"),
  NAME_TOO_LONG(422, "name-too-long"),
  ABN_NOT_11_DIGITS(422, "abn-not-11-digits"),
  ABN_WRONG(422, "abn-wrong"),
  EMAIL_WRONG(422, "email-wrong"),
  /** The answer names everything that must be corrected. */
  DETAILS_WRONG(422, "details-wrong"),
  /** An invitation. The answer names everything that must be corrected. */
  INVITATION_WRONG(422, "invitation-wrong"),
  /** A check of a practice. The answer names everything that must be corrected. */
  CHECK_WRONG(422, "check-wrong"),
  /** A call before a reset. The answer names everything that must be corrected. */
  CALL_WRONG(422, "call-wrong"),
  /** A new entry of the Directory. The answer names everything that must be corrected. */
  ENTRY_WRONG(422, "entry-wrong"),
  /** A call to an Old Practice. The answer names everything that is missing. */
  ENTRY_CALL_WRONG(422, "entry-call-wrong"),
  /** A Request. The answer names everything that must be corrected. */
  REQUEST_WRONG(422, "request-wrong"),
  /** It can't be read as a day, so it was no try. */
  NOT_A_DATE(422, "not-a-date"),
  BIRTH_DATE_WRONG(422, "birth-date-wrong"),
  /** The form can't be signed like this. The answer names everything that is missing. */
  SIGNATURE_WRONG(422, "signature-wrong"),
  /** Who helps or who signs. The answer names everything that must be corrected. */
  SIGNER_WRONG(422, "signer-wrong"),
  /** What Staff saw of whoever signed. The answer says why it can't be recorded. */
  SIGNER_CHECK_WRONG(422, "signer-check-wrong"),
  /** How the Patient was checked. The answer says why it can't be recorded. */
  PATIENT_CHECK_WRONG(422, "patient-check-wrong"),
  /** No reason for closing a Request was chosen, or something is wrong with the own words. */
  CLOSING_WRONG(422, "closing-wrong"),
  /** Nothing is in the note, or too much. The answer says which. */
  NOTE_WRONG(422, "note-wrong"),
  CODE_TOO_OLD(422, "code-too-old"),
  /** It doesn't have six digits, so it was no try. */
  NOT_A_CODE(422, "not-a-code"),
  /** Whatever it is, no Request can have it as its Reference, so it was no try. */
  NOT_A_REFERENCE(422, "not-a-reference"),
  /** The browser keeps nothing that the server gives it, so nothing can be open in it. */
  COOKIES_NEEDED(422, "cookies-needed"),
  /** The last email to this address found no mailbox, or was marked as spam. */
  ADDRESS_HOPELESS(409, "address-hopeless"),
  /** Somebody else, or another window, saved something since the page was loaded. */
  DETAILS_CHANGED(409, "details-changed"),
  /** Somebody, or another window, recorded something else for this check of a practice. */
  CHECK_CHANGED(409, "check-changed"),
  /** A value that isn't in the range of the setting. The answer names the range. */
  SETTING_OUT_OF_RANGE(422, "setting-out-of-range"),
  /** It makes no sense together with another setting. The answer names that one. */
  SETTING_CONTRADICTS(422, "setting-contradicts"),
  /** The setting has another value than the page showed. */
  SETTING_CHANGED(409, "setting-changed"),
  /** The practice can change no more settings for now. The answer says when it can. */
  SETTING_LIMIT(429, "setting-limit"),
  /** The words of an email. The answer names everything that must be corrected. */
  EMAIL_WORDS_WRONG(422, "email-words-wrong"),
  /** Of an answer, or why a practice is stopped: longer than it can be. Nothing was kept. */
  REASON_TOO_LONG(422, "reason-too-long"),
  /** The email has other words than the page showed. */
  EMAIL_WORDS_CHANGED(409, "email-words-changed"),
  /** Why a practice is stopped. Only the Super Admin reads it. */
  REASON_MISSING(422, "reason-missing"),
  /** Before a suspension ends, somebody must say that no sign-in is left to be reset. */
  RESETS_NOT_CONFIRMED(422, "resets-not-confirmed"),
  /** The practice was stopped again, or something else, since the page was loaded. */
  STOP_CHANGED(409, "stop-changed"),
  /** Something is missing in the details of the practice, so it can't be checked yet. */
  PRACTICE_NOT_READY(409, "practice-not-ready"),
  /** A person or an open invitation has it, in any practice. The answer never says which. */
  EMAIL_TAKEN(409, "email-taken"),
  /** The person has joined, or the invitation was cancelled. */
  INVITATION_ENDED(409, "invitation-ended"),
  /** Nobody could manage the practice without this person, so nothing was changed. */
  LAST_PRACTICE_ADMIN(409, "last-practice-admin"),
  /** Whoever was reset can become a Practice Admin only after the new set-up. */
  RESET_OPEN(409, "reset-open"),
  /** Nobody called the practice for this reset, or it was too long ago. */
  CALL_NEEDED(409, "call-needed"),
  /** The practice has no checked phone number, so no Practice Admin can be reset. */
  NUMBER_NOT_CHECKED(409, "number-not-checked"),
  /** Another window or computer chose another mode since the page last asked. */
  MODE_CHANGED(409, "mode-changed"),
  /** The same for the colours. */
  PALETTE_CHANGED(409, "palette-changed"),
  CODES_REPLACED(409, "codes-replaced"),
  KEY_REPLACED(409, "key-replaced"),
  /** Another practice has it. The names of those are in the answer. */
  ABN_IN_USE(409, "abn-in-use"),
  /** Entries of the Directory that look like the new one, and that the person wasn't shown yet. */
  ENTRY_SIMILAR(409, "entry-similar"),
  /** FilesAcross must first say whether the entry is there twice, so nobody can confirm it yet. */
  ENTRY_DOUBTFUL(409, "entry-doubtful"),
  /** FilesAcross found that the entry is the same Old Practice as another one, which stays. */
  ENTRY_MERGED(409, "entry-merged"),
  /** FilesAcross didn't accept the entry, so nobody can use it. The answer never says why. */
  ENTRY_REJECTED(409, "entry-rejected"),
  /** A form names one Old Practice under two names, so nobody can sign it like this. */
  ENTRY_TWICE(409, "entry-twice"),
  /** As the two before, but a part of the form is signed, so Staff can't change it any more. */
  ENTRY_REJECTED_SIGNED(409, "entry-rejected-signed"),
  ENTRY_TWICE_SIGNED(409, "entry-twice-signed"),
  /** For the Super Admin: the entry was decided in another way. The answer says how. */
  ENTRY_DECIDED(409, "entry-decided"),
  /** For the Super Admin: the entry that should stay waits itself. */
  ENTRY_WAITS(409, "entry-waits"),
  /** For the Super Admin: the entry that should stay was itself merged or rejected. */
  ENTRY_GONE(409, "entry-gone"),
  /** For the Super Admin: both entries were used, so they can't be merged. */
  ENTRY_IN_USE(409, "entry-in-use"),
  /** The form names the Old Practice under another name, and nobody said yet that they saw both. */
  NAMES_NOT_CONFIRMED(409, "names-not-confirmed"),
  /** Emails to its address came back or were marked as spam, so nobody sends there any more. */
  ENTRY_ADDRESS_STOPPED(409, "entry-address-stopped"),
  /** Whoever called, and added the number, can't be the one who says that it is listed. */
  SECOND_PERSON_NEEDED(409, "second-person-needed"),
  /** The Super Admin decides about every call to an Old Practice now. */
  ONLY_FILESACROSS_CONFIRMS(409, "only-filesacross-confirms"),
  /** Somebody decided already, or a newer call took the place of this one. */
  ENTRY_CALL_DECIDED(409, "entry-call-decided"),
  /** Open Requests for the same Patient and Old Practice that the person wasn't shown yet. */
  REQUEST_EXISTS(409, "request-exists"),
  /** Somebody else, or another window, changed what one signature is for, since it was shown. */
  PACK_CHANGED(409, "pack-changed"),
  /** What was signed can't be changed. */
  PACK_SIGNED(409, "pack-signed"),
  /** Somebody signed on a screen meanwhile, so the scan of a paper isn't needed any more. */
  FORM_SIGNED(409, "form-signed"),
  /** The paper doesn't say what the form says now. The answer says which version does. */
  PAPER_VERSION(409, "paper-version"),
  /** What was typed from the paper. The answer names everything that must be corrected. */
  PAPER_WRONG(422, "paper-wrong"),
  /** The Request has another status than the page showed. */
  REQUEST_CHANGED(409, "request-changed"),
  /** For this reason nobody can open it again, or it is too late. The answer says why. */
  CANNOT_REOPEN(409, "cannot-reopen"),
  /** It ended before, in another way or for another reason. */
  REQUEST_ENDED(409, "request-ended"),
  /** It was sent, so it can't be sent as one that wasn't. */
  REQUEST_SENT(409, "request-sent"),
  /** Its Record has arrived, so it can't be withdrawn or closed any more. */
  REQUEST_RECEIVED(409, "request-received"),
  /** The email address that was given on the phone was stopped already, for whichever entry. */
  ENTRY_EMAIL_STOPPED(409, "entry-email-stopped"),
  /** The entry has no address yet, so there is nothing to replace. */
  ENTRY_NO_ADDRESS(409, "entry-no-address"),
  /** The entry has this address already. */
  ENTRY_SAME_ADDRESS(409, "entry-same-address"),
  /** The new address belongs to the own practice, or to somebody in it. */
  ENTRY_OWN_EMAIL(409, "entry-own-email"),
  /** Somebody wants to replace the address already. It never says who, or of which practice. */
  ENTRY_CHANGE_WAITS(409, "entry-change-waits"),
  /** Somebody decided about the new address already, or the time for that is over. */
  ENTRY_CHANGE_DECIDED(409, "entry-change-decided"),
  /** The entry has another address since, or somebody wants to replace it now. */
  ENTRY_CHANGE_NOT_LAST(409, "entry-change-not-last"),
  /** Only whoever proposed a new address can take that back. */
  NOT_THE_PROPOSER(409, "not-the-proposer"),
  /** The Old Practice has another confirmed address than the page showed. */
  ADDRESS_CHANGED(409, "address-changed"),
  /** Something must be done before the Request can be sent. The page of it shows what. */
  REQUEST_NOT_READY(409, "request-not-ready"),
  /** An Upload Link that works no longer, or not now. Opening it again says why. */
  LINK_CHANGED(409, "link-changed"),
  /** This press saved the note before, and a Practice Admin deleted it since then. */
  NOTE_DELETED(409, "note-deleted"),
  /** The link of the Old Practice is over, so letting it go on would help nobody. */
  LINK_ENDED(409, "link-ended"),
  /** That link works as long as any link can, so nobody can give it more time. */
  LINK_LONGEST(409, "link-longest"),
  /** There is an answer already, which counts. The answer says which. */
  ALREADY_ANSWERED(409, "already-answered"),
  /** Every Request of it ended. */
  PACK_ENDED(409, "pack-ended"),
  /** The same form was sent before with other details, which were used. */
  FORM_USED(409, "form-used"),
  /** After too many wrong dates of birth. Only another code or email from the practice helps. */
  FORM_LOCKED(409, "form-locked"),
  /** Somebody, or another press, emailed this form since the page was loaded. */
  FORM_EMAIL_CHANGED(409, "form-email-changed"),
  /** An email from this practice was marked as spam at this address. */
  FORM_EMAIL_REFUSED(409, "form-email-refused"),
  /** Somebody, or another window, recorded or corrected the check of whoever signed since then. */
  SIGNER_CHECK_CHANGED(409, "signer-check-changed"),
  /** The same for the check of the Patient, which can also have ended. */
  PATIENT_CHECK_CHANGED(409, "patient-check-changed"),
  /** Something was sent because of what was to be changed, so it stays. */
  PACK_SENT(409, "pack-sent"),
  /** What is stored isn't what was signed. Nobody is shown it. */
  SIGNED_FORM_CHANGED(409, "signed-form-changed"),
  /** There are as many passkeys as there can be. One must be removed first. */
  PASSKEYS_FULL(409, "passkeys-full"),
  /** Never fewer than two: a replacement must be added and used before one is removed. */
  PASSKEY_NEEDED(409, "passkey-needed"),
  /** The device doesn't say whose passkey it is, so nobody could sign in with it later. */
  PASSKEY_UNSUITABLE(409, "passkey-unsuitable"),
  /** The question for a passkey was asked again since, or is too old. That isn't a wrong try. */
  QUESTION_ENDED(409, "question-ended"),
  /** What the page shows has changed, so it must show the new list before anything else. */
  LIST_CHANGED(409, "list-changed"),
  /** Nobody can send files here yet, whatever they are for. */
  UPLOADS_OFF(409, "uploads-off"),
  /** The Request went on, or its files were sent, so none can be added, removed or sent now. */
  FILES_CLOSED(409, "files-closed"),
  /** The page showed other files than there are, so it must show them before anybody sends them. */
  FILES_CHANGED(409, "files-changed"),
  /** A file wasn't accepted, and nobody replaced it or chose to go on without it. */
  FILES_REFUSED(409, "files-refused"),
  /** Somebody must say first whose a file is. */
  FILES_WAITING(409, "files-waiting"),
  /** Somebody gave the other answer about this file before. */
  FILE_ANSWERED(409, "file-answered"),
  /** Without this file, nothing would be left to send. */
  LAST_FILE(409, "last-file"),
  /** A file hasn't arrived yet, so nothing can be sent. */
  FILES_NOT_READY(409, "files-not-ready"),
  /** It isn't the file whose upload was begun. */
  FILE_CHANGED(409, "file-changed"),
  /** The store doesn't have all parts of the file. The answer says which must be sent. */
  PARTS_MISSING(409, "parts-missing"),
  /** The parts of this file were sent too often. Only removing it and adding it again helps. */
  FILE_STUCK(409, "file-stuck"),
  /** A file that can't be sent. The answer says why. */
  FILE_REFUSED(422, "file-refused"),
  /** No more files for this Request for now. The answer says when. */
  UPLOAD_LIMIT(429, "upload-limit"),
  TOO_MANY_TRIES(429, "too-many-tries"),
  /** From one address in a minute, whatever they were about. It says nothing about any code. */
  TOO_MANY_CALLS(429, "too-many-calls"),
  /** No more codes for now. The answer says when the next one is possible. */
  CODE_LIMIT(429, "code-limit"),
  /**
   * The practice can send no more invitations for now. The answer says when the next one can go.
   */
  INVITATION_LIMIT(429, "invitation-limit"),
  /** No more links after a reset for now. The answer says when the next one can go. */
  RESET_LIMIT(429, "reset-limit"),
  /** No more changes of the password for now. The answer says when the next one is possible. */
  PASSWORD_LIMIT(429, "password-limit"),
  /** The practice can add no more to the Directory for now. The answer says when it can. */
  ENTRY_LIMIT(429, "entry-limit"),
  /**
   * The practice can record no more calls to Old Practices for now. The answer says when it can.
   */
  ENTRY_CALL_LIMIT(429, "entry-call-limit"),
  /** The practice can start no more Requests for now. The answer says when it can. */
  REQUEST_LIMIT(429, "request-limit"),
  /** "Send" was pressed too often for this Request. The answer says when it can be sent. */
  SENDING_LIMIT(429, "sending-limit"),
  /** No more checks of this Patient for now. The answer says when the next one can be recorded. */
  PATIENT_CHECK_LIMIT(429, "patient-check-limit"),
  /** The person can open no more Requests for now. The answer says when it is possible again. */
  OPENING_LIMIT(429, "opening-limit"),
  /**
   * The copy of this form was downloaded too often for now. The answer says when it is possible.
   */
  COPY_LIMIT(429, "copy-limit"),
  /**
   * The form, or the practice, had too many emails for now. The answer says when the next can go.
   */
  FORM_EMAIL_LIMIT(429, "form-email-limit"),
  /** The files of this Request were downloaded too often for now. The answer says when again. */
  TOO_MANY_DOWNLOADS(429, "too-many-downloads"),
  /** No more notes on this Request for now. The answer says when the next one can be added. */
  NOTE_LIMIT(429, "note-limit"),
  /** Of a pause or of a reminder. The answer says why, and which days are possible. */
  DAY_WRONG(422, "day-wrong"),
  /** The pause needs a longer link. The answer says until when, and nobody has said yes to that. */
  LINK_TOO_SHORT(409, "link-too-short"),
  /** Days for the reminders of this Request were changed too often. The answer says when again. */
  DATE_LIMIT(429, "date-limit"),
  /**
   * No public page can be used at this address, or it isn't open in this browser. The same for
   * every reason and for an address that nobody has, so nobody learns more.
   */
  PAGE_NOT_AVAILABLE(404, "page-not-available"),
  /**
   * There were too many searches from this browser or this internet connection within an hour.
   * Nothing was looked for.
   */
  PAGE_SEARCH_LIMIT(429, "page-search-limit"),
  /** The form of a public page. The answer names everything that must be corrected. */
  PUBLIC_FORM_WRONG(422, "public-form-wrong"),
  /** This server has no public pages yet, so none can be switched on. */
  PUBLIC_PAGES_CLOSED(409, "public-pages-closed"),
  /** The page showed something else about the public page. Nothing was changed. */
  PUBLIC_PAGE_CHANGED(409, "public-page-changed"),
  /**
   * It has characters that no address can have, or the wrong length. The answer proposes another.
   */
  ADDRESS_MISSHAPEN(422, "address-misshapen"),
  /**
   * It is taken, looks like a taken one, or is reserved. The answer doesn't say which, and proposes
   * another.
   */
  ADDRESS_NOT_FREE(422, "address-not-free"),
  /** One that the page has already looks the same, so it leads there. Nothing was changed. */
  ADDRESS_OPENS_PAGE(409, "address-opens-page"),
  /** Too many addresses were refused for this practice. The answer says when again. */
  ADDRESS_LIMIT(429, "address-limit"),
  /**
   * There were too many codes for public pages within an hour: for this browser, this internet
   * connection, this page or all of them. The answer doesn't say which. Nothing was sent.
   */
  PAGE_CODES_LIMIT(429, "page-codes-limit"),
  /** Too many wrong codes from this browser or this internet connection. Nothing was compared. */
  PAGE_CODE_BLOCKED(429, "page-code-blocked"),
  /** The email address on the form isn't confirmed for it. Nothing was signed. */
  PAGE_CODE_NEEDED(409, "page-code-needed"),
  /** The form of a public page says something else now. The answer has it. Nothing was signed. */
  PUBLIC_FORM_CHANGED(409, "public-form-changed"),
  /** It was signed before, and said something else then. */
  PUBLIC_FORM_SIGNED_BEFORE(409, "public-form-signed-before"),
  /**
   * Nobody downloaded some of the files, so nobody can say whose they are. The answer names them by
   * their IDs.
   */
  FILES_NOT_DOWNLOADED(409, "files-not-downloaded"),
  /**
   * The Old Practice added missing files, which are being checked. What the person wants would
   * delete them, and the page didn't say so.
   */
  ADDITIONS_RUNNING(409, "additions-running"),
  /** Nobody wrote what is missing. */
  MESSAGE_MISSING(422, "message-missing"),
  MESSAGE_TOO_LONG(422, "message-too-long"),
  /** A file has no answer to whose it is, or two. Nothing was blocked. */
  ANSWERS_MISSING(422, "answers-missing"),
  /** Every file is the Patient's, so nothing was blocked. */
  NOTHING_TO_BLOCK(422, "nothing-to-block"),
  INTERNAL_ERROR(500, "internal-error"),
  TEMPORARILY_UNAVAILABLE(503, "temporarily-unavailable"),
  DATABASE_UNAVAILABLE(503, "database-unavailable");

  private final int status;
  private final String code;

  ProblemCode(int status, String code) {
    this.status = status;
    this.code = code;
  }

  public int status() {
    return status;
  }

  public String code() {
    return code;
  }
}
