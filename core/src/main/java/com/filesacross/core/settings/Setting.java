package com.filesacross.core.settings;

/**
 * Every setting, declared once (AD-11). Each one is a number with a range, and none can switch a
 * protection off (Q-18). The screen is made from this list: {@link SettingGroup} and {@link
 * Running} don't compile without a new one, and neither does the staff app without its words.
 */
public enum Setting {
  WRONG_SIGN_IN_TRIES(
      "sign-in.wrong-tries", Type.COUNT, 5, 3, 10, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** The clock starts with the last wrong try. */
  SIGN_IN_LOCK(
      "sign-in.lock", Type.MINUTES, 15, 5, 60, ChangedBy.SUPER_ADMIN, Behaviour.FIXED_AT_START),
  /**
   * Higher than for one account, because a practice shares one address. They are counted, and the
   * address stays blocked, for as long as an account stays locked.
   */
  WRONG_SIGN_IN_TRIES_PER_ADDRESS(
      "sign-in.wrong-tries-per-address",
      Type.COUNT,
      20,
      10,
      100,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** The clock starts with the sign-in. */
  SESSION_LENGTH(
      "session.length", Type.HOURS, 8, 1, 12, ChangedBy.SUPER_ADMIN, Behaviour.FIXED_AT_START),
  /** For the link of the private command. The clock starts when the command makes it. */
  SET_UP_LINK(
      "set-up-link.length",
      Type.MINUTES,
      30,
      5,
      60,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * For the link in an invitation. The clock starts when it is sent, and again with each next one.
   */
  INVITATION(
      "invitation.length", Type.DAYS, 7, 1, 30, ChangedBy.SUPER_ADMIN, Behaviour.FIXED_AT_START),
  /** For the link after a reset. The clock starts when it is sent, and again with each next one. */
  RESET_LINK(
      "reset-link.length", Type.HOURS, 24, 1, 72, ChangedBy.SUPER_ADMIN, Behaviour.FIXED_AT_START),
  /**
   * How long after a call to the practice the Super Admin can reset the Practice Admin that it was
   * about. The clock starts when the call is recorded.
   */
  RESET_CALL(
      "reset-call.length",
      Type.MINUTES,
      60,
      15,
      240,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * How long the Super Admin can act in a practice without doing anything. The clock starts again
   * with everything that the person does.
   */
  HELP_IDLE(
      "practice-help.idle",
      Type.MINUTES,
      60,
      5,
      60,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /** After it was suspended, and between two emails to the Super Admin who hasn't decided yet. */
  SUSPENSION_REMINDER(
      "suspension.reminder", Type.DAYS, 7, 1, 30, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** Links to one person. Those of the practice and those of the Super Admin are counted apart. */
  RESET_LINKS_PER_PERSON(
      "reset-link.per-person-per-day", Type.COUNT, 5, 2, 20, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * Links that the people of one practice send. The Super Admin has as many while acting in it, and
   * isn't limited elsewhere.
   */
  RESET_LINKS_PER_PRACTICE(
      "reset-link.per-practice-per-day",
      Type.COUNT,
      30,
      10,
      200,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /**
   * What the people of one practice send, again too, and what is refused because somebody has the
   * address. As above for the Super Admin.
   */
  INVITATION_EMAILS_PER_DAY(
      "invitation.emails-per-day", Type.COUNT, 30, 10, 200, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** By the person, each with an email about it. */
  PASSWORD_CHANGES_PER_DAY(
      "password-change.per-day", Type.COUNT, 5, 3, 20, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * What the people of one practice add to a list that all practices share, so that none can fill
   * it.
   */
  SHARED_ENTRIES_PER_DAY(
      "shared-entry.per-day", Type.COUNT, 30, 5, 200, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * Calls about entries of such a list that the people of one practice record. Far more than
   * anybody makes, so it stops only programs.
   */
  SHARED_ENTRY_CALLS_PER_DAY(
      "shared-entry-call.per-day", Type.COUNT, 50, 10, 500, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** That one form to sign may name. */
  RECIPIENTS_PER_FORM(
      "form.recipients", Type.COUNT, 10, 1, 20, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * What the people of one practice start. Far more than anybody needs, so it stops only mistakes.
   */
  NEW_REQUESTS_PER_DAY(
      "new-request.per-day", Type.COUNT, 500, 100, 5000, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * How often one person opens a request, because each opening is kept. Far more than anybody
   * needs, so it stops only programs.
   */
  REQUEST_OPENINGS_PER_DAY(
      "request-opening.per-day",
      Type.COUNT,
      1000,
      200,
      10_000,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** For a code that is emailed. The clock starts when somebody asks for it. */
  EMAILED_CODE(
      "emailed-code.length",
      Type.MINUTES,
      20,
      5,
      30,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * For one purpose in one practice, whatever the addresses are. For a Request, whether they were
   * asked for with its link or its Reference. A visitor can press as often for one Reference.
   */
  EMAILED_CODES_PER_HOUR(
      "emailed-code.per-hour", Type.COUNT, 3, 1, 5, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * Of a Reply Inbox. Afterwards the code is dead, and only another one helps. For a link, by one
   * browser or from one network: afterwards that visitor is blocked, and nobody else. The same for
   * a typed Reference.
   */
  WRONG_EMAILED_CODE_TRIES(
      "emailed-code.wrong-tries", Type.COUNT, 5, 3, 5, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * From one network, whatever the links are. Afterwards that visitor is blocked, as above. What
   * anybody does with a typed Reference counts too, also asking for a code.
   */
  WRONG_LINK_CODES_BY_NETWORK(
      "link-code.wrong-tries-by-network",
      Type.COUNT,
      20,
      10,
      50,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** How long such a visitor stays blocked. The clock starts with the last wrong try. */
  LINK_CODE_BLOCK(
      "link-code.block", Type.MINUTES, 60, 30, 240, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * For one link within 24 hours, by anybody, also with the Reference. Afterwards it is locked
   * until Staff unlock it.
   */
  WRONG_LINK_CODES_UNTIL_LOCK(
      "link-code.wrong-tries-until-lock",
      Type.COUNT,
      20,
      10,
      50,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** Without activity after the code. The clock starts again with each one. */
  LINK_IDLE(
      "link.idle", Type.MINUTES, 60, 15, 120, ChangedBy.SUPER_ADMIN, Behaviour.FIXED_AT_START),
  /** How long before that end the page warns. */
  LINK_WARNING("link.warning", Type.MINUTES, 1, 1, 5, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** The clock starts when a browser is remembered for one link. With 0, none is. */
  REMEMBERED_BROWSER(
      "remembered-browser.length",
      Type.DAYS,
      30,
      0,
      30,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /** For the code on the screen with which another device opens a form. */
  SIGNING_CODE(
      "signing-code.length",
      Type.MINUTES,
      10,
      2,
      30,
      ChangedBy.PRACTICE_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * For one form. Each cancels the last and is kept in the History. Far more than anybody needs, so
   * it stops only mistakes and programs.
   */
  SIGNING_CODES_PER_DAY(
      "signing-code.per-day", Type.COUNT, 50, 20, 200, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** To the question that comes before the form. Afterwards only another code helps. */
  WRONG_SIGNING_ANSWERS(
      "signing.wrong-answers", Type.COUNT, 5, 3, 5, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** Without activity on the device of the practice. The clock starts again with each one. */
  TABLET_IDLE(
      "signing.tablet-idle",
      Type.MINUTES,
      5,
      2,
      15,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * The same on the visitor's own phone, which nobody else takes next, and for a form that a link
   * in an email opened.
   */
  PHONE_IDLE(
      "signing.phone-idle",
      Type.MINUTES,
      30,
      10,
      60,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * From the moment when the code was used, whatever happens on the device. So nobody can keep a
   * form open that others have forgotten.
   */
  SIGNING_LONGEST(
      "signing.longest", Type.MINUTES, 60, 15, 240, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * Files that were begun for one subject and that nothing belongs to yet, within about an hour.
   * More only come from a store that doesn't work, or from a program.
   */
  UNFINISHED_FILES(
      "unfinished-file.per-subject", Type.COUNT, 20, 5, 100, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * How long before the end the form warns. Never more than half of the time, or it would warn all
   * the time.
   */
  SIGNING_WARNING("signing.warning", Type.MINUTES, 1, 1, 5, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** How long before its end a session warns. */
  SESSION_WARNING(
      "session.warning", Type.MINUTES, 10, 2, 30, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** The clock starts when a computer is remembered. With 0, none is. */
  REMEMBERED_COMPUTER(
      "remembered-computer.length",
      Type.DAYS,
      30,
      0,
      30,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /** The same for a Super Admin. */
  REMEMBERED_COMPUTER_OF_SUPER_ADMIN(
      "remembered-computer.length-super-admin",
      Type.DAYS,
      7,
      0,
      30,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /** In one set. The product requirements give this number and no range. */
  RECOVERY_CODES(
      "recovery-codes.count",
      Type.COUNT,
      10,
      10,
      10,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /** For a signature. The clock starts when a request begins to wait for it. */
  REQUEST_TO_SIGN(
      "request.sign-within",
      Type.DAYS,
      14,
      1,
      60,
      ChangedBy.PRACTICE_ADMIN,
      Behaviour.FIXED_AT_START),
  /** For the first sending of what was signed. The clock starts with the signature. */
  REQUEST_TO_SEND(
      "request.send-within",
      Type.MONTHS,
      6,
      1,
      12,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /** After somebody pressed "Send". Until then they, or a colleague, can undo it. */
  TIME_TO_UNDO(
      "request.undo-within",
      Type.SECONDS,
      10,
      5,
      60,
      ChangedBy.PRACTICE_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * Of one request, undone or not. Each is kept in the History. Far more than anybody needs, so it
   * stops only programs. Undoing always works.
   */
  SENDINGS_PER_DAY(
      "request.sendings-per-day", Type.COUNT, 20, 5, 100, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * Of one request, whatever the reason for each was. One whose email surely never left doesn't
   * count. So nobody fills the mailbox of another business.
   */
  SENT_PER_DAY("request.sent-per-day", Type.COUNT, 3, 1, 10, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * For the link with which somebody sends files to the practice. The clock starts when it is sent.
   */
  UPLOAD_LINK(
      "upload-link.length",
      Type.DAYS,
      60,
      14,
      180,
      ChangedBy.PRACTICE_ADMIN,
      Behaviour.FIXED_AT_START),
  /** How long before the end of {@link #REQUEST_TO_SEND} the practice is told. */
  REQUEST_WARNING("request.warning", Type.DAYS, 7, 1, 30, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * How long a request that nobody signed stays after it was closed. Then it is deleted. The
   * command that does it never deletes anything before the lowest value here.
   */
  UNSIGNED_REQUEST_KEPT(
      "request.unsigned-kept",
      Type.DAYS,
      30,
      7,
      90,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /** For one use of a passkey, or for making one. The clock starts when the page asks for it. */
  PASSKEY_CHALLENGE(
      "passkey-challenge.length",
      Type.MINUTES,
      5,
      2,
      10,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * Whose word is enough to take an address for a list that all practices share: 1 is a person of a
   * checked practice, and 2 only the Super Admin.
   */
  WHO_MAY_CONFIRM(
      "shared-entry.who-may-confirm", Type.CHOICE, 1, 1, 2, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * Whether a request asks for no USB sticks: 1 is yes, and 2 is no. It counts for the email and
   * for the page behind its link. An email that was made keeps what it says.
   */
  NO_USB_STICKS(
      "request.no-usb-sticks", Type.CHOICE, 1, 1, 2, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /**
   * How often a page that shows what is open asks whether anything changed. Not in a hidden tab.
   */
  OPEN_LIST_REFRESH(
      "open-list.refresh", Type.SECONDS, 15, 5, 60, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** On one Request within 24 hours. One that was deleted still counts. */
  NOTES_PER_DAY(
      "request.notes-per-day", Type.COUNT, 50, 5, 500, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * After how long somebody is reminded that a proposal to replace an address of such a list waits.
   * Once, and as with the next one, the clock starts when it is proposed.
   */
  CHANGE_REMINDER(
      "shared-entry-change.reminder",
      Type.DAYS,
      1,
      1,
      7,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * How long such a proposal waits. Until then, everything that went to that address is on hold, in
   * every practice.
   */
  CHANGE_TIME_OUT(
      "shared-entry-change.length",
      Type.DAYS,
      3,
      2,
      14,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START),
  /** All files together that somebody sends for one Request at once, of 1,048,576 bytes each. */
  UPLOAD_SIZE("upload.size", Type.MEGABYTES, 500, 100, 1000, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** The same for their number. */
  UPLOAD_FILES("upload.files", Type.COUNT, 100, 10, 500, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** For one Request within 24 hours. A file that was removed still counts. */
  UPLOAD_SIZE_PER_DAY(
      "upload.size-per-day",
      Type.MEGABYTES,
      2000,
      500,
      10_000,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** As above, for the number of files that were begun. */
  UPLOADS_PER_DAY(
      "upload.files-per-day", Type.COUNT, 300, 50, 1000, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** For the scan of a form that somebody signed on paper. */
  PAPER_SIZE("paper-form.size", Type.MEGABYTES, 20, 5, 30, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** For one Request within 24 hours. A scan that was removed or not accepted still counts. */
  PAPER_SCANS_PER_DAY(
      "paper-form.scans-per-day", Type.COUNT, 20, 5, 100, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * How long a file stays that nobody sends to the practice. The clock starts for each file with
   * its upload.
   */
  UNSENT_UPLOAD(
      "upload.unsent-kept", Type.HOURS, 24, 1, 72, ChangedBy.SUPER_ADMIN, Behaviour.FIXED_AT_START),
  /** Whether such files are accepted: 1 is yes, and 2 is no. The same for the five below. */
  ACCEPT_PDF("upload.accept-pdf", Type.CHOICE, 1, 1, 2, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  ACCEPT_PNG("upload.accept-png", Type.CHOICE, 1, 1, 2, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  ACCEPT_JPG("upload.accept-jpg", Type.CHOICE, 1, 1, 2, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  ACCEPT_TIFF("upload.accept-tiff", Type.CHOICE, 1, 1, 2, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  ACCEPT_XML("upload.accept-xml", Type.CHOICE, 1, 1, 2, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  ACCEPT_ZIP("upload.accept-zip", Type.CHOICE, 1, 1, 2, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * After how long without an answer another business is reminded, by the calendar there. The clock
   * starts when the request is sent, with each reminder, and when it goes on after an answer.
   */
  REMINDER_INTERVAL(
      "reminder.interval", Type.DAYS, 5, 2, 30, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /** For each sending. With 0, none is sent. It protects nobody. */
  REMINDERS("reminder.number", Type.COUNT, 4, 0, 10, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /** The full hour, on weekdays, at the business that gets them. */
  REMINDER_HOUR("reminder.hour", Type.COUNT, 9, 8, 11, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * To one mailbox, from all practices together. The others wait for the next weekday, and no
   * practice learns why.
   */
  REMINDERS_PER_MORNING(
      "reminder.per-morning", Type.COUNT, 10, 1, 50, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** Without a result for so long, a new scan is asked for and the Super Admin is told. */
  SCAN_LATE("upload.scan-late", Type.MINUTES, 30, 10, 240, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * How often a new scan is asked for. After that the file only waits. With the highest numbers of
   * both, it can be deleted as unsent before that.
   */
  SCAN_TRIES("upload.scan-tries", Type.COUNT, 5, 1, 10, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** What may come out of one file, over everything in it. As the three below. */
  UNPACKED_SIZE(
      "upload.unpacked-size",
      Type.MEGABYTES,
      2048,
      256,
      4096,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  UNPACKED_FILES(
      "upload.unpacked-files",
      Type.COUNT,
      5000,
      100,
      10_000,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** ZIPs in ZIPs, with the outer one. */
  UNPACKED_LEVELS(
      "upload.unpacked-levels", Type.COUNT, 3, 1, 5, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** For one look into one file. RuntimeMaxSec of the unit that does it is above the highest. */
  CHECK_TIME("upload.check-time", Type.MINUTES, 5, 1, 10, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * After somebody sent files, how long their checks can take before both sides hear of it. As with
   * the three below, nothing keeps an old value.
   */
  CHECK_DELAY_TOLD(
      "upload.check-delay-told", Type.HOURS, 4, 1, 24, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * After so long, files whose checks haven't ended are deleted. With this one, the one below and
   * {@link #UNSENT_UPLOAD} at their highest, no file is older than 13 days, and the store deletes
   * everything after 14.
   */
  LONGEST_CHECK("upload.longest-check", Type.DAYS, 7, 2, 7, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * How long a question about files that weren't accepted stands only on the page. With 0, the
   * email about it leaves at once.
   */
  QUESTION_EMAIL(
      "upload.question-email", Type.MINUTES, 5, 0, 60, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** Without an answer to such a question, all files that it is about are deleted. */
  QUESTION_UNANSWERED(
      "upload.question-unanswered", Type.HOURS, 72, 24, 72, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** How far ahead another business can choose the day of a reminder itself. */
  LATEST_CHOSEN_REMINDER(
      "reminder.latest-chosen", Type.DAYS, 30, 7, 60, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /**
   * How long a link works after a pause of its reminders that it had to be extended for. Read when
   * somebody does that. Less than a week could leave no time for the reminder after the pause.
   */
  LINK_AFTER_PAUSE(
      "upload-link.after-pause", Type.DAYS, 14, 7, 30, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /**
   * Since a link was made, however often it is extended. A suspension or a hold comes on top. A new
   * one never gets more than this either. It never shortens a link that was sent.
   */
  LONGEST_LINK(
      "upload-link.longest", Type.DAYS, 180, 60, 180, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * For one request within 24 hours: how often its practice can pause, and, counted apart, how
   * often the other business can choose a day. Ending a pause always works.
   */
  DATE_CHANGES_PER_DAY(
      "reminder.date-changes-per-day",
      Type.COUNT,
      10,
      5,
      50,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /**
   * How long an emailed link to a form works. The clock starts when somebody sends it. It ends
   * earlier when nobody can sign the form any more.
   */
  EMAILED_FORM(
      "form.emailed", Type.DAYS, 14, 1, 60, ChangedBy.PRACTICE_ADMIN, Behaviour.FIXED_AT_START),
  /** Of one form, within 24 hours. One that never left counts too. */
  FORM_EMAILS_PER_DAY(
      "form.emails-per-day", Type.COUNT, 3, 1, 10, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** The same for all forms of one practice, so that nobody can flood others through it. */
  FORM_EMAILS_PER_PRACTICE(
      "form.emails-per-practice-per-day",
      Type.COUNT,
      100,
      20,
      500,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /**
   * How far a PDF is read to find the name and the date of birth. Behind that, a person is asked.
   * This one and the next are as high as was measured with the memory of the program.
   */
  SEARCHED_PAGES(
      "upload.searched-pages",
      Type.COUNT,
      20_000,
      100,
      20_000,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** On one page, which is in the memory as a whole. */
  SEARCHED_LETTERS(
      "upload.searched-letters",
      Type.COUNT,
      50_000,
      5_000,
      50_000,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** So much longer a link works when somebody gives it more time, up to {@link #LONGEST_LINK}. */
  UPLOAD_LINK_EXTENSION(
      "upload-link.extension", Type.DAYS, 30, 7, 60, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /**
   * How long before the end of such a link the practice is told. Halfway through its life, when
   * that is later.
   */
  UPLOAD_LINK_WARNING(
      "upload-link.warning", Type.DAYS, 7, 1, 30, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /**
   * How often one browser can search the Old Practices from a public page within an hour (G-10).
   * Whoever can't search any more types the name instead. It is never more than the next one.
   */
  PAGE_SEARCHES_PER_BROWSER(
      "page.searches-per-browser-per-hour",
      Type.COUNT,
      100,
      30,
      300,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** The same for everybody on one internet connection, over all public pages. */
  PAGE_SEARCHES_PER_NETWORK(
      "page.searches-per-network-per-hour",
      Type.COUNT,
      1000,
      300,
      5000,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /**
   * The same for 65,536 neighbouring networks of IPv6, because one customer can have so many. It is
   * never less than the one before.
   */
  PAGE_SEARCHES_PER_WIDE_NETWORK(
      "page.searches-per-wide-network-per-hour",
      Type.COUNT,
      5000,
      5000,
      50_000,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /**
   * Of the received files of one request, all together. One person gets at most half of them, so
   * that nobody can use up what the others need. That is three times as many as {@link
   * #UPLOAD_FILES}, and far more than anybody needs, so it stops only programs. It doesn't limit
   * how many different files somebody can take with a session that isn't theirs.
   */
  DOWNLOADS_PER_DAY(
      "download.per-day", Type.COUNT, 600, 100, 3000, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * How long a code for the form on a public page works (G-22). Other codes have a time of their
   * own.
   */
  PAGE_CODE("page.code-life", Type.MINUTES, 10, 5, 30, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** How many such codes one browser can ask for within an hour (G-2). */
  PAGE_CODES_PER_BROWSER(
      "page.codes-per-browser-per-hour",
      Type.COUNT,
      5,
      3,
      10,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** The same for everybody on one internet connection. */
  PAGE_CODES_PER_NETWORK(
      "page.codes-per-network-per-hour",
      Type.COUNT,
      30,
      10,
      200,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /**
   * The same for a wide network of IPv6, because one customer of an internet company can have
   * thousands of networks. It is never less than the one before, and never more than for all pages.
   */
  PAGE_CODES_PER_WIDE_NETWORK(
      "page.codes-per-wide-network-per-hour",
      Type.COUNT,
      90,
      30,
      200,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** The same for everybody on the page of one practice. It is never more than the next one. */
  PAGE_CODES_PER_PAGE(
      "page.codes-per-page-per-hour",
      Type.COUNT,
      60,
      20,
      300,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** The same for everybody on all public pages. */
  PAGE_CODES_OF_ALL(
      "page.codes-of-all-pages-per-hour",
      Type.COUNT,
      300,
      100,
      3000,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /**
   * How many such codes one email address gets within an hour, over all pages. Nobody is told when
   * there were too many. It is never more than the next one.
   */
  PAGE_CODES_PER_ADDRESS(
      "page.codes-per-address-per-hour",
      Type.COUNT,
      3,
      1,
      5,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** The same within a day. */
  PAGE_CODES_PER_ADDRESS_PER_DAY(
      "page.codes-per-address-per-day",
      Type.COUNT,
      10,
      3,
      20,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** After so many wrong ones, a browser must wait. It is never more than the next one. */
  WRONG_PAGE_CODES(
      "page.wrong-codes-per-browser", Type.COUNT, 5, 3, 5, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /** The same for everybody on one internet connection. */
  WRONG_PAGE_CODES_BY_NETWORK(
      "page.wrong-codes-per-network",
      Type.COUNT,
      20,
      10,
      50,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** The same for a wide network of IPv6, as above. It is never less than the one before. */
  WRONG_PAGE_CODES_BY_WIDE_NETWORK(
      "page.wrong-codes-per-wide-network",
      Type.COUNT,
      60,
      20,
      150,
      ChangedBy.SUPER_ADMIN,
      Behaviour.LIVE),
  /** How long they must wait. */
  PAGE_CODE_BLOCK(
      "page.wrong-codes-block", Type.MINUTES, 60, 30, 240, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * How long received files stay that nobody confirmed. The clock starts when the practice gets
   * them. A suspension comes on top.
   */
  UNCONFIRMED_RECORD(
      "record.unconfirmed-kept",
      Type.DAYS,
      30,
      7,
      60,
      ChangedBy.PRACTICE_ADMIN,
      Behaviour.FIXED_AT_START),
  /** How long before that the practice is warned for the first time. */
  UNCONFIRMED_WARNING(
      "record.unconfirmed-warning", Type.DAYS, 7, 1, 14, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /** The same for the last time. When this is the longer one, there is only this warning. */
  UNCONFIRMED_LAST_WARNING(
      "record.unconfirmed-last-warning",
      Type.DAYS,
      1,
      1,
      14,
      ChangedBy.PRACTICE_ADMIN,
      Behaviour.LIVE),
  /**
   * How long the link for an Old Practice goes on after a Record arrived without one of its files,
   * only for adding what is missing. It is over at the end of that day, and a day before the files
   * that arrived are deleted at the latest. A suspension or a hold comes on top.
   */
  INCOMPLETE_LINK(
      "upload-link.incomplete",
      Type.DAYS,
      7,
      1,
      14,
      ChangedBy.PRACTICE_ADMIN,
      Behaviour.FIXED_AT_START),
  /**
   * After so many full weekdays, somebody phones an Old Practice that hasn't opened a request. It
   * is a number and no time, because weekends don't count.
   */
  NOT_OPENED_CALL(
      "call.not-opened", Type.COUNT, 3, 1, 10, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /** For so long at most somebody can put off a call. A day that was chosen before stays. */
  LATEST_CALL_AGAIN(
      "call.latest-again", Type.DAYS, 14, 1, 30, ChangedBy.PRACTICE_ADMIN, Behaviour.LIVE),
  /**
   * How often a private person hears within 24 hours that there is a problem with one request, by
   * email or in a call. One more is dropped, because the person was asked to phone already.
   */
  PROBLEM_MESSAGES_PER_DAY(
      "person.problem-per-day", Type.COUNT, 1, 1, 3, ChangedBy.SUPER_ADMIN, Behaviour.LIVE),
  /**
   * How long a received file stays after somebody blocked it, because it may belong to somebody
   * else. Nobody can open it meanwhile. A suspension doesn't make it longer.
   */
  WRONG_PATIENT_KEPT(
      "record.wrong-patient-kept",
      Type.DAYS,
      7,
      1,
      30,
      ChangedBy.SUPER_ADMIN,
      Behaviour.FIXED_AT_START);

  public enum Type {
    COUNT,
    /** Each has 1,048,576 bytes, as Windows shows the size of a file. */
    MEGABYTES,
    /**
     * One of a few ways, each with a number. None is 0. One of them can mean "off", but only for
     * something that protects nothing, such as a sentence.
     */
    CHOICE,
    SECONDS,
    MINUTES,
    HOURS,
    DAYS,
    /** By the calendar, so not each one is as long. */
    MONTHS
  }

  public enum ChangedBy {
    SUPER_ADMIN,
    /** For the own practice. The Super Admin sets what counts for a practice that chose nothing. */
    PRACTICE_ADMIN
  }

  public enum Behaviour {
    /** The deadline is calculated and stored when its clock starts. */
    FIXED_AT_START,
    /** Read each time. */
    LIVE
  }

  private final String key;
  private final Type type;
  private final int startingValue;
  private final int lowest;
  private final int highest;
  private final ChangedBy changedBy;
  private final Behaviour behaviour;

  Setting(
      String key,
      Type type,
      int startingValue,
      int lowest,
      int highest,
      ChangedBy changedBy,
      Behaviour behaviour) {
    this.key = key;
    this.type = type;
    this.startingValue = startingValue;
    this.lowest = lowest;
    this.highest = highest;
    this.changedBy = changedBy;
    this.behaviour = behaviour;
  }

  public String key() {
    return key;
  }

  public Type type() {
    return type;
  }

  public int startingValue() {
    return startingValue;
  }

  public int lowest() {
    return lowest;
  }

  public int highest() {
    return highest;
  }

  public ChangedBy changedBy() {
    return changedBy;
  }

  public Behaviour behaviour() {
    return behaviour;
  }

  public boolean allows(int value) {
    return value >= lowest && value <= highest;
  }
}
