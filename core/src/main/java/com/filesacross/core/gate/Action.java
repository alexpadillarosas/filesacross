package com.filesacross.core.gate;

/** Everything that can be done, who may do it, and what kind of work it is for a practice. */
public enum Action implements Gate.Rule {
  SEE_SYSTEM_STATUS(Who.ANYONE),
  /** With the link of the private command, an invitation or a reset, which is checked too. */
  SET_UP_OWN_ACCOUNT(Who.ANYONE),
  SIGN_IN(Who.ANYONE),
  /** Whether this browser holds a token that makes the code needless. */
  SEE_WHETHER_REMEMBERED(Who.ANYONE),
  SEE_OWN_SESSION(Who.ANY_SESSION),
  SIGN_OUT(Who.ANY_SESSION),
  CONNECT_NEW_APP(Who.CONNECTING_APP),
  MAKE_FIRST_RECOVERY_CODES(Who.SAVING_CODES),
  MAKE_NEW_RECOVERY_CODES(Who.SIGNED_IN),
  CONFIRM_RECOVERY_CODES(Who.SAVING_CODES_OR_SIGNED_IN),
  FORGET_COMPUTERS(Who.SIGNED_IN),
  /** With the password so far and a code. */
  CHANGE_OWN_PASSWORD(Who.SIGNED_IN),
  /** Light, dark, or as the computer has it. */
  CHOOSE_OWN_MODE(Who.SIGNED_IN),
  /** Of the own screens. The one of the practice is one of its details. */
  CHOOSE_OWN_PALETTE(Who.SIGNED_IN),
  LIST_PRACTICES(Who.SUPER_ADMIN),
  CREATE_PRACTICE(Who.SUPER_ADMIN),
  LIST_PEOPLE_OF_PRACTICE(Who.SUPER_ADMIN),
  /** Whether a practice is genuine, and what it says about itself. */
  SEE_PRACTICE_CHECKS(Who.SUPER_ADMIN),
  /** For the first time, or corrected. Whatever the condition of the practice. */
  RECORD_PRACTICE_CHECK(Who.SUPER_ADMIN),
  /** What is stopped in a practice, since when and why, and what is open in it. */
  SEE_PRACTICE_STOPS(Who.SUPER_ADMIN),
  /** Everything of it. Nobody does or undoes one of these four while acting in a practice. */
  SUSPEND_PRACTICE(Who.SUPER_ADMIN),
  END_SUSPENSION(Who.SUPER_ADMIN),
  /** What is open can still be finished. */
  STOP_NEW_REQUESTS(Who.SUPER_ADMIN),
  ALLOW_NEW_REQUESTS(Who.SUPER_ADMIN),
  INVITE_PRACTICE_ADMIN(Who.SUPER_ADMIN),
  /** To the same address, or to a corrected one. */
  SEND_INVITATION_AGAIN(Who.SUPER_ADMIN),
  CANCEL_INVITATION(Who.SUPER_ADMIN),
  /** Whether a Practice Admin can be reset now, and which number to call before. */
  SEE_RESET_OF_PRACTICE_ADMIN(Who.SUPER_ADMIN_OR_SUPPORT),
  /** A call to the checked number of the practice, which confirmed that a reset is wanted. */
  RECORD_RESET_CALL(Who.SUPER_ADMIN_OR_SUPPORT),
  /** Only after such a call. Another Practice Admin can never do it. */
  RESET_PRACTICE_ADMIN(Who.SUPER_ADMIN_OR_SUPPORT),
  /** What counts for the platform. No setting switches a protection off. */
  SEE_SETTINGS(Who.SUPER_ADMIN),
  CHANGE_SETTING(Who.SUPER_ADMIN),
  /** What the own practice may choose itself. */
  SEE_OWN_SETTINGS(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  CHANGE_OWN_SETTING(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /**
   * How many Requests a new time would count for. Not for the Super Admin, who never changes a
   * Request of a practice.
   */
  COUNT_OWN_OPEN_WORK(Who.PRACTICE_ADMIN, Work.OPEN),
  /** What was changed in the details of the own practice, and by whom. */
  SEE_CHANGES_OF_DETAILS(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** The same for its people. */
  SEE_CHANGES_OF_PEOPLE(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** Begin to act in a practice, with its settings and accounts only. In one tab. */
  HELP_PRACTICE(Who.SUPER_ADMIN),
  /** The person did something, so the time without activity begins again. */
  GO_ON_HELPING(Who.SUPPORT),
  STOP_HELPING(Who.SUPPORT),
  /** Where the Super Admin acted, when, and which pages were looked at. No practice sees it. */
  SEE_HELP_HISTORY(Who.SUPER_ADMIN),
  SEE_EMAIL_WORDS(Who.SUPER_ADMIN),
  /** Never what must stay in them. */
  CHANGE_EMAIL_WORDS(Who.SUPER_ADMIN),
  /** While it is suspended, its people see that, and their own account. */
  SEE_OWN_PRACTICE(Who.PERSON_OF_PRACTICE, Work.OPEN),
  SEE_PRACTICE_DETAILS(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** Not while the practice is suspended, which freezes everything (FR-1). */
  CHANGE_PRACTICE_DETAILS(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** A new address, another code for it, or giving it up. */
  CHANGE_REPLY_INBOX(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** With the code from that email. */
  CONFIRM_REPLY_INBOX(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** Everybody of the own practice, and who is invited. */
  LIST_OWN_PEOPLE(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  INVITE_TO_OWN_PRACTICE(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  SEND_OWN_INVITATION_AGAIN(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  CANCEL_OWN_INVITATION(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** Of somebody in the own practice, also the own one. */
  CHANGE_ROLE(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** From the own practice, also oneself. */
  REMOVE_PERSON(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** Of the own practice. */
  RESET_STAFF(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** In a list that all practices share, whichever product has one. */
  FIND_SHARED_ENTRY(Who.PERSON_OF_PRACTICE, Work.NEW),
  /** One of them that is known already, for example because something open is about it. */
  SEE_SHARED_ENTRY(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** For everybody, although only the own practice and the Super Admin may know who did it. */
  ADD_SHARED_ENTRY(Who.PERSON_OF_PRACTICE, Work.NEW),
  /**
   * A call to whoever an entry is about, which gave an address. Every practice can trust the
   * address then, so only one that was checked itself may do it.
   */
  RECORD_SHARED_ENTRY_CALL(Who.PERSON_OF_PRACTICE, Work.SENDING),
  /**
   * The same after emails to the address came back, when it is right all the same. What was sent
   * there can only be sent again then, so it goes on as that does.
   */
  CONFIRM_ADDRESS_AGAIN(Who.PERSON_OF_PRACTICE, Work.SENDING_AGAIN),
  /** Of somebody else, about a number that this person added: whether it is really listed. */
  DECIDE_SHARED_ENTRY_CALL(Who.PERSON_OF_PRACTICE, Work.NEW),
  /**
   * The same for a call about an address that is right all the same. It can also be dropped, which
   * needs no practice that was checked. Taking it needs {@link #TAKE_ADDRESS_AGAIN} too.
   */
  DECIDE_ADDRESS_AGAIN(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** One of either kind, for any practice. The Super Admin never records a call. */
  DECIDE_SHARED_ENTRY_CALL_OF_PRACTICE(Who.SUPER_ADMIN),
  /** Which practice recorded which call, and what became of it. */
  SEE_SHARED_ENTRY_CALLS(Who.SUPER_ADMIN),
  /**
   * Taking the address of such a call for every practice. Asked about the practice of the call,
   * whoever decides.
   */
  CONFIRM_SHARED_ENTRY(Who.WORKER, Work.SENDING),
  /** The same for one that was confirmed before and is right all the same. */
  TAKE_ADDRESS_AGAIN(Who.WORKER, Work.SENDING_AGAIN),
  /**
   * Another address for such an entry, which was given on the phone. It puts what was sent to the
   * old one on hold in every practice, so only a practice that was checked itself may do it.
   */
  PROPOSE_SHARED_ENTRY_CHANGE(Who.PERSON_OF_PRACTICE, Work.SENDING),
  /** Of somebody else in the practice. An approval needs {@link #CONFIRM_SHARED_ENTRY} too. */
  DECIDE_SHARED_ENTRY_CHANGE(Who.PERSON_OF_PRACTICE, Work.NEW),
  /** By whoever proposed it. It only ends something. */
  TAKE_BACK_SHARED_ENTRY_CHANGE(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** For any practice, alone or after its second person. Never while helping one. */
  DECIDE_SHARED_ENTRY_CHANGE_OF_PRACTICE(Who.SUPER_ADMIN),
  /** After a wrong approval. As above. */
  REVERSE_SHARED_ENTRY_CHANGE(Who.SUPER_ADMIN),
  /** Which practice proposed which change, and what became of it. */
  SEE_SHARED_ENTRY_CHANGES(Who.SUPER_ADMIN),
  /** New entries that look like earlier ones, with the practice that added each. */
  SEE_WAITING_ENTRIES(Who.SUPER_ADMIN),
  /** Whether such an entry is another one, the same one, or none that anybody may use. */
  DECIDE_WAITING_ENTRY(Who.SUPER_ADMIN),
  /** Also for a practice that nobody has checked yet (FR-1). */
  PREPARE_REQUEST(Who.PERSON_OF_PRACTICE, Work.NEW),
  /** One that is there. While the practice is suspended, nobody sees whom it is about. */
  SEE_REQUEST(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** Which people of the practice opened one, and when. */
  SEE_WHO_OPENED_REQUEST(Who.PRACTICE_ADMIN, Work.OPEN),
  /** What it says. Adding another recipient is preparing one, too. */
  CHANGE_REQUEST(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** Whom something is about: that Staff compared the details, or that this was a mistake. */
  CHECK_PRIVATE_PERSON(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** Of whoever signed something for somebody else: that Staff saw who it is, and why they may. */
  CHECK_SIGNER(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** The code with which another device opens the form. The last one, and its form, end. */
  SHOW_SIGNING_CODE(Who.PERSON_OF_PRACTICE, Work.SHOWN_TO_VISITORS),
  /** With the code, which is checked too. What it opens is asked about once it is found. */
  USE_SIGNING_CODE(Who.ANYONE),
  /** Whoever had something open, if anybody. Nobody has to have a session to be rid of it. */
  LEAVE_SIGNING(Who.ANYONE),
  /** Being there, and answering the question that comes first. It shows nothing private. */
  GO_ON_SIGNING(Who.SIGNER, Work.SHOWN_TO_VISITORS),
  SEE_WHAT_IS_SIGNED(Who.CONFIRMED_SIGNER, Work.SHOWN_TO_VISITORS),
  /** Because something in it is wrong. */
  RETURN_UNSIGNED(Who.CONFIRMED_SIGNER, Work.SHOWN_TO_VISITORS),
  SIGN(Who.CONFIRMED_SIGNER, Work.SHOWN_TO_VISITORS),
  /** Only the browser that did it hears that it did, and nothing else. It has nothing open then. */
  SEE_WHETHER_SIGNED(Who.ANYONE),
  /**
   * With an Upload Link, which is checked too: seeing who asks, having a code sent, and entering
   * it. What it opens is asked about once it is found.
   */
  USE_LINK(Who.ANYONE),
  /**
   * With a typed Reference instead of a link, and the code. Until that is right, nobody hears
   * whether there is such a Request.
   */
  USE_REFERENCE(Who.ANYONE),
  /** Whatever a link opens. Asked with every use of it, also before a code is sent. */
  OPEN_LINK(Who.LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** After the right code, or in a browser that was remembered then. */
  GO_ON_WITH_LINK(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** All that was sent with the link, with the copy of what was signed. */
  SEE_WHAT_WAS_SENT(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** That copy as a PDF. */
  DOWNLOAD_WHAT_WAS_SIGNED(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** Nobody has to have a visit to be rid of it. */
  LEAVE_LINK(Who.ANYONE),
  /** Something else than sending what was asked for. Some answers end the link. */
  ANSWER_REQUEST(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** The day on which whoever has the link wants to be reminded of it. */
  CHOOSE_REMINDER(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /**
   * After an answer that ended the link, nothing is open any more. Only the page that sent it knows
   * what to ask, and it hears yes or no and nothing else.
   */
  SEE_WHETHER_ANSWERED(Who.ANYONE),
  /** The files that were added for what a link asks for, and what can still be added. */
  SEE_UPLOADS(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** Adding one, each part of it, and its end. */
  UPLOAD_FILE(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** Before or after it was sent. Whoever has the link open can remove each one. */
  REMOVE_UPLOAD(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** One that wasn't accepted, so that the others can be sent without it. */
  LEAVE_OUT_UPLOAD(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** To say whose a file is that nobody else can tell, and to take that back. */
  CONFIRM_FILE(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** What was sent, so that it isn't sent any more. The files stay. */
  TAKE_BACK_UPLOADS(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** All of them together. */
  SEND_RECORDS(Who.CONFIRMED_LINK_HOLDER, Work.SHOWN_TO_VISITORS),
  /** After too many wrong codes. It only lets the same business go on as before. */
  UNLOCK_LINK(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /**
   * Because whoever it is about doesn't want it any more. Nobody can open it again. As the next
   * one, it needs no practice that was checked, because it only ends something.
   */
  WITHDRAW_REQUEST(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** For a reason of the practice. It can be opened again later. */
  CLOSE_REQUEST(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /**
   * One that had closed. It sends nothing, so it needs no practice that was checked. But it is work
   * that goes on from the beginning, so it stops with what is new.
   */
  REOPEN_REQUEST(Who.PERSON_OF_PRACTICE, Work.NEW),
  /**
   * For the first time, or after it was opened again. Asked when somebody presses, and again when
   * it really leaves (FR-1).
   */
  SEND_REQUEST(Who.PERSON_OF_PRACTICE, Work.SENDING),
  /** One that was sent before. Asked twice, as above. */
  SEND_REQUEST_AGAIN(Who.PERSON_OF_PRACTICE, Work.SENDING_AGAIN),
  /** Before it has left. It only stops something, so it needs no practice that was checked. */
  UNDO_SENDING(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** After an answer that left the link as it was. The other business can go on with it. */
  RESUME_REQUEST(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** Until a day, also changed or ended earlier. It only delays what is sent by itself. */
  PAUSE_REMINDERS(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** The same link works for longer. It never brings back one that ended. */
  EXTEND_LINK(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** Only for the people of the practice, whatever the status of the Request is. */
  ADD_NOTE(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** For good. Nobody changes a note. */
  DELETE_NOTE(Who.PRACTICE_ADMIN, Work.OPEN),
  /** By the platform to somebody of a practice, whatever its condition. */
  EMAIL_INVITATION(Who.WORKER),
  /** For the practice itself, so nothing leaves while it is suspended. */
  EMAIL_REPLY_INBOX_CODE(Who.WORKER, Work.OPEN),
  /** To the Super Admin, whatever the condition of the practice. */
  EMAIL_PRACTICE_CHANGED(Who.WORKER),
  /** As above. Nobody has decided yet about one that is suspended. */
  EMAIL_PRACTICE_STILL_SUSPENDED(Who.WORKER),
  /** As above. A stored file isn't what it was. */
  EMAIL_FILE_CHANGED(Who.WORKER),
  /** Files wait too long for a check. It is about no practice. */
  EMAIL_SCANS_LATE(Who.WORKER),
  /** For the practice itself, so nothing leaves while it is suspended. */
  EMAIL_REQUEST_ENDS_SOON(Who.WORKER, Work.OPEN),
  /** As above, about a link that was sent. Afterwards the practice is warned again. */
  EMAIL_LINK_ENDS_SOON(Who.WORKER, Work.OPEN),
  /** As above, but it waits for the end of the suspension until it is too old. */
  EMAIL_REQUEST_ANSWERED(Who.WORKER, Work.OPEN),
  /** What was sent is something open. While the practice is suspended, the email waits. */
  EMAIL_REQUEST(Who.WORKER, Work.OPEN),
  /** It names the practice, so it waits for the end of a suspension until it is too old. */
  EMAIL_REQUEST_ENDED(Who.WORKER, Work.OPEN),
  /** As above. A check of the practice that is missing doesn't stop it. */
  EMAIL_REQUEST_REMINDER(Who.WORKER, Work.OPEN),
  /** What became of files that were sent. It waits as the one above. */
  EMAIL_ABOUT_UPLOADS(Who.WORKER, Work.OPEN),
  /** Somebody waits for it on a page that says nothing while the practice is suspended. */
  EMAIL_LINK_CODE(Who.WORKER, Work.SHOWN_TO_VISITORS),
  /** About a proposal that also holds up other practices, whatever the condition of this one. */
  EMAIL_CHANGE_REMINDER(Who.WORKER),
  /** From us to an address that no practice uses any more. As above. */
  EMAIL_ADDRESS_REPLACED(Who.WORKER),
  /** A reset, or a changed password. Whoever it is about must know, whatever the condition. */
  EMAIL_ABOUT_SIGN_IN(Who.WORKER),
  /** Also codes, and what visitors opened with them. */
  REMOVE_EXPIRED_SIGN_INS(Who.WORKER, Work.CLEAN_UP),
  /** That nothing belongs to, because what they were made for didn't succeed. */
  REMOVE_UNFINISHED_FILES(Who.WORKER, Work.CLEAN_UP),
  /** Whose time is over, or that were given up. Also while the practice is suspended. */
  REMOVE_UNSENT_UPLOADS(Who.WORKER, Work.CLEAN_UP),
  /**
   * What the scanner and our own check say about a file, and what follows for it. Also while the
   * practice is suspended: an unsafe file goes at once, and nobody hears of it before the end.
   */
  CHECK_UPLOADS(Who.WORKER, Work.CLEAN_UP),
  /** So that nobody can remove what was signed, whatever the condition of the practice. */
  LOCK_SENT_FILES(Who.WORKER, Work.CLEAN_UP),
  /** Proposals that nobody decided in time, because other practices wait for them. */
  END_OVERDUE_CHANGES(Who.WORKER, Work.CLEAN_UP),
  /** What a proposal means for a Request: its History, and what doesn't work any more. */
  NOTE_ADDRESS_CHANGES(Who.WORKER, Work.CLEAN_UP),
  /**
   * After two shared entries were found to be one. Whatever the condition of the practice, because
   * nothing is sent with it, and the entry that it names can't be used any more.
   */
  MOVE_REQUESTS_OF_ENTRY(Who.WORKER, Work.CLEAN_UP),
  /**
   * Whose time to be signed or sent is over, and the warning before. Not while the practice is
   * suspended, because then nobody of it can do anything about it.
   */
  END_OVERDUE_REQUESTS(Who.WORKER, Work.OPEN),
  /** Of a Request that is sent and has no answer. Nothing is made for a suspended practice. */
  REMIND_OLD_PRACTICES(Who.WORKER, Work.OPEN),
  /**
   * The days that somebody chose for the reminders of a Request, and why, once they are over. Also
   * while the practice is suspended, because nothing is sent with it.
   */
  CLEAR_PAST_DAYS(Who.WORKER, Work.CLEAN_UP),
  /** For good, some time after they were closed, whatever the condition of the practice. */
  DELETE_UNSIGNED_REQUESTS(Who.SERVER_COMMAND),
  CREATE_SUPER_ADMIN(Who.SERVER_COMMAND),
  RESET_SUPER_ADMIN(Who.SERVER_COMMAND),
  /** Nobody else has any. */
  SEE_OWN_PASSKEYS(Who.SUPER_ADMIN),
  /** With a passkey in use, or before there are two with the password and a code. */
  CHANGE_OWN_PASSKEYS(Who.SUPER_ADMIN),
  /** To whoever signs, in the name of the practice. */
  EMAIL_FORM(Who.PERSON_OF_PRACTICE, Work.SHOWN_TO_VISITORS),
  /**
   * With the link in that email and an answer. Whether the practice allows it is asked with {@link
   * #GO_ON_SIGNING}, as soon as the link says which practice it is.
   */
  OPEN_EMAILED_FORM(Who.ANYONE),
  /** What was sent is something open. While the practice is suspended, the email waits. */
  EMAIL_FORM_TO_SIGN(Who.WORKER, Work.OPEN),
  /**
   * With its address. Whether the practice allows it is asked with {@link #USE_PUBLIC_PAGE}, as
   * soon as the address says which practice it is.
   */
  OPEN_PUBLIC_PAGE(Who.ANYONE),
  /**
   * Everything on the page. Whether the page is on, and whether this server has pages at all, isn't
   * asked here but in {@code PublicPages}.
   */
  USE_PUBLIC_PAGE(Who.PAGE_VISITOR, Work.NEW_FROM_VISITORS),
  SEE_OWN_PUBLIC_PAGE(Who.PRACTICE_ADMIN_OR_SUPPORT, Work.OPEN),
  /** All checks must count now, as for everything that leaves the practice. */
  SWITCH_PUBLIC_PAGE_ON(Who.PRACTICE_ADMIN, Work.SENDING),
  SWITCH_PUBLIC_PAGE_OFF(Who.PRACTICE_ADMIN, Work.OPEN),
  SEE_PUBLIC_PAGE_OF_PRACTICE(Who.SUPER_ADMIN),
  /** Beside the one that the practice chose, which goes on. */
  ADD_PUBLIC_PAGE_ADDRESS(Who.SUPER_ADMIN),
  /**
   * To the practice, once all that was sent together passed its checks. A product that is off or a
   * check of the practice that is missing doesn't stop it, and a suspension does.
   */
  RELEASE_RECORDS(Who.WORKER, Work.OPEN),
  /** Where they arrived, once the practice has them. Also while it is suspended. */
  REMOVE_RELEASED_ORIGINALS(Who.WORKER, Work.CLEAN_UP),
  /** The receipt for what was sent. It waits for the end of a suspension until it is too old. */
  EMAIL_SENDING_RECEIPT(Who.WORKER, Work.OPEN),
  /**
   * After a release the link is over, and nothing is open any more. Only the browser that entered
   * its code hears that it happened, and when. Everybody else hears no.
   */
  SEE_RELEASE(Who.ANYONE),
  /** That one can also say once that it wants to hear of FilesAcross. */
  ANSWER_INVITATION(Who.ANYONE),
  /** Of those who are asked, only what everybody may know, for the form on that page. */
  SEARCH_FROM_PUBLIC_PAGE(Who.PAGE_VISITOR, Work.NEW_FROM_VISITORS),
  /** What was typed on that page, to show the form with it. Nothing of it is stored. */
  CHECK_PUBLIC_FORM(Who.PAGE_VISITOR, Work.NEW_FROM_VISITORS),
  /**
   * Also to read the names of what the practice received, so nobody sees a file that they can't
   * download. Never the Super Admin, in no mode: what is in a Record is no business of ours.
   */
  DOWNLOAD_RECORD(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** That files are here. It waits for the end of a suspension until it is too old. */
  EMAIL_RECORD_ARRIVED(Who.WORKER, Work.OPEN),
  /** By email, to confirm the address that stands on that form. */
  ASK_FOR_PAGE_CODE(Who.PAGE_VISITOR, Work.NEW_FROM_VISITORS),
  ENTER_PAGE_CODE(Who.PAGE_VISITOR, Work.NEW_FROM_VISITORS),
  /** That form. Everything that it makes waits for the practice, and nothing is sent. */
  SIGN_ON_PUBLIC_PAGE(Who.CONFIRMED_PAGE_VISITOR, Work.NEW_FROM_VISITORS),
  /** Without a page that can be used, nobody can type it any more, so it ends. */
  SEND_PAGE_CODE(Who.WORKER, Work.NEW_FROM_VISITORS),
  /** That the practice has the form. It waits for the end of a suspension. */
  SEND_PAGE_FORM_SIGNED(Who.WORKER, Work.OPEN),
  /**
   * That all received files belong to the right person. Then every copy is deleted for good. As
   * with downloading, never the Super Admin, in no mode.
   */
  CONFIRM_FILES(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /**
   * Received files that nobody confirmed in time, and the warnings before. Not while the practice
   * is suspended, because then nobody of it can do anything about it, and the time stands still.
   */
  END_UNCONFIRMED_RECORDS(Who.WORKER, Work.OPEN),
  /** These warnings, and the receipts after a confirmation. They wait as the one above. */
  EMAIL_ABOUT_RECORDS(Who.WORKER, Work.OPEN),
  /** Puts off a call about something open, for everybody of the practice. It sends nothing. */
  CHOOSE_CALL_AGAIN(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** That somebody told a private person on the phone what no email could. */
  END_CALL_TO_PERSON(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /**
   * For a request that is complete already. It goes to the other business again, as new work does,
   * so it can be stopped without stopping what is open. From every other status it is {@link
   * #SEND_REQUEST_AGAIN}.
   */
  ASK_FOR_FILES_AFTER_COMPLETE(Who.PERSON_OF_PRACTICE, Work.SENDING),
  /** What somebody signs on paper, for one recipient. It names the practice, as the screen does. */
  PRINT_FORM(Who.PERSON_OF_PRACTICE, Work.SHOWN_TO_VISITORS),
  /** The scan of it, and to say that it is the right one. */
  ATTACH_PAPER_FORM(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /**
   * What became of a request, to whoever it is about or who signed for that person. It waits for
   * the end of a suspension. After a week only the one that the request was sent still leaves, and
   * when it leaves it is asked again whether that is true. For the others, somebody must phone.
   */
  EMAIL_PRIVATE_PERSON(Who.WORKER, Work.OPEN),
  /**
   * Received files that may belong to somebody else. Nobody gets them any more, and they are
   * deleted some days later. As with downloading, never the Super Admin, in no mode.
   */
  BLOCK_FILES(Who.PERSON_OF_PRACTICE, Work.OPEN),
  /** Those files. Also while the practice is suspended. */
  MOVE_AND_DELETE_BLOCKED_FILES(Who.WORKER, Work.CLEAN_UP),
  /** That files were blocked, to both businesses. It waits for the end of a suspension. */
  EMAIL_FILES_BLOCKED(Who.WORKER, Work.OPEN),
  /** The same to the Super Admin, whatever the condition of the practice. */
  EMAIL_FILES_BLOCKED_TO_SUPER_ADMIN(Who.WORKER);

  public enum Who {
    /** Visitors, with a grant or without, and signed-in people. */
    ANYONE,
    /** Everybody with a session, also while a step of the sign-in is missing. */
    ANY_SESSION,
    /** Only who used a recovery code and has no authenticator app yet. */
    CONNECTING_APP,
    /** Only who must still save recovery codes to finish the sign-in. */
    SAVING_CODES,
    SAVING_CODES_OR_SIGNED_IN,
    /** Everybody who is signed in completely. */
    SIGNED_IN,
    /** Signed in completely, and not the Super Admin. */
    PERSON_OF_PRACTICE,
    /** Signed in completely, for the own practice. */
    PRACTICE_ADMIN,
    /** Signed in completely, outside every practice. */
    SUPER_ADMIN,
    /** A Practice Admin, or the Super Admin who acts in the practice. */
    PRACTICE_ADMIN_OR_SUPPORT,
    /** The Super Admin, whether acting in a practice or not. */
    SUPER_ADMIN_OR_SUPPORT,
    /** Only the Super Admin who acts in a practice. */
    SUPPORT,
    /** A visitor who opened a form to sign with its code, and nothing else. */
    SIGNER,
    /** That one, after the right answer to the question that comes first. */
    CONFIRMED_SIGNER,
    /** A visitor with an Upload Link, and nothing else. */
    LINK_HOLDER,
    /** That one, after the right code. */
    CONFIRMED_LINK_HOLDER,
    /** A visitor with the public page of a practice open, and nothing else. */
    PAGE_VISITOR,
    /** That one, after the right code for the address on the form that it is about. */
    CONFIRMED_PAGE_VISITOR,
    SERVER_COMMAND,
    /** What the server does by itself for a practice. */
    WORKER
  }

  private final Who who;
  private final Work work;

  /** About a person's own account, or work of the platform. */
  Action(Who who) {
    this(who, Work.NOT_OF_A_PRACTICE);
  }

  Action(Who who, Work work) {
    this.who = who;
    this.work = work;
  }

  @Override
  public Who who() {
    return who;
  }

  @Override
  public Work work() {
    return work;
  }
}
