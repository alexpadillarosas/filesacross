package com.filesacross.core.history;

/** What the History can record. A name never changes its meaning, because entries stay forever. */
public enum HistoryEvent {
  ACCOUNT_CREATED,
  /**
   * Before the set-up was finished, or in an invitation. Of an invitation, the old and the new one
   * are details, so that the practice sees where its link went. An entry without them is older.
   */
  EMAIL_CHANGED,
  SET_UP_LINK_MADE,
  SET_UP_FINISHED,
  /** Everything that the person could sign in with ended, and a link was made. */
  SIGN_IN_RESET,
  /** Another link for the same reset. The one before stopped working. */
  RESET_LINK_SENT_AGAIN,
  /**
   * The Super Admin called the checked number of the practice, which is a detail, before resetting
   * the person that it is about.
   */
  RESET_CALL_RECORDED,
  /** By the person, with the password before and a code. The other sessions ended with it. */
  PASSWORD_CHANGED,
  SIGNED_IN,
  SIGN_IN_REFUSED,
  /** Too many wrong tries for one account. Later tries are refused until the lock ends. */
  SIGN_IN_LOCKED,
  /** Too many wrong tries from one address, whatever the accounts were. */
  ADDRESS_BLOCKED,
  SIGNED_OUT,
  /** Its time was over. Recorded when somebody notices: by using it, or at the next sign-in. */
  SESSION_ENDED,
  /** Shown to the person. They don't work yet, and the earlier ones still do. */
  RECOVERY_CODES_MADE,
  /** From now on only these work. */
  RECOVERY_CODES_SAVED,
  /** The old authenticator app, the other sessions and the remembered computers stopped with it. */
  RECOVERY_CODE_USED,
  /** A new authenticator app, after a recovery code. */
  AUTHENTICATOR_CONNECTED,
  /** A signed-in person asked for something that needs the password and a code again. */
  CONFIRMATION_REFUSED,
  COMPUTER_REMEMBERED,
  /** One computer, because its token didn't fit. The reason is a detail. */
  COMPUTER_FORGOTTEN,
  /** All of them, with the other sessions, because the person asked for it. */
  ALL_COMPUTERS_FORGOTTEN,
  /** By the Super Admin. It is the first entry of that practice. */
  PRACTICE_CREATED,
  /**
   * With the role, and the address that got the link. An entry without the address is older. Its
   * subject is the ID that the person gets with joining.
   */
  INVITATION_SENT,
  /** With a new link. The one before stopped working. */
  INVITATION_SENT_AGAIN,
  /**
   * Somebody has the address already. Its subject is the invitation that was sent again, or nothing
   * for a new one. It says neither the address nor who has it.
   */
  INVITATION_REFUSED,
  /** By a person, or together with the end of the role of whoever sent it. */
  INVITATION_CANCELLED,
  /** The person finished the set-up, and belongs to the practice from then on. */
  INVITATION_ACCEPTED,
  /** With the old and the new one. Its subject is the person, as in the next one. */
  ROLE_CHANGED,
  /** The person can't sign in any more. The name stays with the ID. */
  PERSON_REMOVED,
  /** With the old and the new value of each one. Its subject is the practice. */
  PRACTICE_DETAILS_CHANGED,
  /** A new address waits for its code, or the one in use is kept after all. */
  REPLY_INBOX_CHANGED,
  /** An address that waited for its code isn't wanted any more. */
  REPLY_INBOX_WITHDRAWN,
  /** Another code, for the same address. */
  CODE_SENT_AGAIN,
  /** An emailed code didn't work. The reason is a detail. */
  CODE_REFUSED,
  /** With its code. From now on it is the one in use, and the one before isn't any more. */
  REPLY_INBOX_CONFIRMED,
  /**
   * By the Super Admin, for the first time or corrected. Which one is a detail, with the old and
   * the new value of what was found. Its subject is the practice, as in the two below.
   */
  PRACTICE_CHECK_RECORDED,
  /** With the last of the three checks. From now on the practice may send. */
  PRACTICE_CHECKED,
  /** Somebody of the practice changed a detail that the checks were about, so none counts now. */
  PRACTICE_CHECKS_ENDED,
  /**
   * With the old and the new value, and where each came from. By the Super Admin for the platform,
   * without a subject, or by a Practice Admin. Then its subject is the practice, as in the next
   * one.
   */
  SETTING_CHANGED,
  /** Because a person wanted it, what was open has the deadline of the new value now. */
  SETTING_APPLIED,
  /** The same for one Request, with the old and the new day. */
  REQUEST_DEADLINE_CHANGED,
  /** By the Super Admin. Which email and which version are details, and never the words. */
  EMAIL_WORDS_CHANGED,
  /**
   * To a list that all practices share. Its subject is the entry. Only the History of the practice
   * that added it has this, so no other one learns who did.
   */
  SHARED_ENTRY_ADDED,
  /**
   * To whoever an entry is about, which gave an address. Its subject is the entry, as in the next
   * three, and as above only this practice has them. The address itself isn't in the History.
   */
  SHARED_ENTRY_CALLED,
  /**
   * The address of such a call is the one that every practice uses from now on. By the caller, or
   * by the second person when the caller had added the number.
   */
  SHARED_ENTRY_CONFIRMED,
  /** The second person didn't find the number on the web page, so the address was dropped. */
  SHARED_ENTRY_NOT_LISTED,
  /** The address of a call wasn't used, because of another call. */
  SHARED_ENTRY_CALL_OVERTAKEN,
  /**
   * Somebody was given another address on the phone and wants to replace the one of the entry. As
   * above, only the History of this practice has this and the next ones, and no address is in it.
   */
  SHARED_ENTRY_CHANGE_PROPOSED,
  /** A second person approved it, and the Super Admin must approve it too. */
  SHARED_ENTRY_CHANGE_SECONDED,
  /** With the last approval that it needed, so the entry has another address now. */
  SHARED_ENTRY_CHANGE_APPROVED,
  SHARED_ENTRY_CHANGE_REJECTED,
  /** By whoever proposed it. */
  SHARED_ENTRY_CHANGE_TAKEN_BACK,
  /** Nobody decided in time. */
  SHARED_ENTRY_CHANGE_TIMED_OUT,
  /** The practice was suspended, and others waited for it. */
  SHARED_ENTRY_CHANGE_CANCELLED,
  /** By the Super Admin. The approval was wrong, so the entry has its earlier address again. */
  SHARED_ENTRY_CHANGE_REVERSED,
  /**
   * The Super Admin decided about an entry that looks like an earlier one: it is another one. Its
   * subject is the entry, as in the next two. Only the History of the platform has these, so no
   * practice learns more than what the entry itself says.
   */
  SHARED_ENTRY_APPROVED,
  /** As above, but both are the same, and the earlier one stays. */
  SHARED_ENTRY_MERGED,
  /** As above, but nobody can use it. */
  SHARED_ENTRY_REJECTED,
  /** What one signature is for, with its Requests. Its subject is the pack, as in the next one. */
  SIGNING_PACK_PREPARED,
  /** Which parts changed is a detail. What they say isn't in the History. */
  SIGNING_PACK_CHANGED,
  /** With the old status, unless it is new, and the new one. Its subject is the Request. */
  REQUEST_STATUS_CHANGED,
  /**
   * With which another device can open what is to be signed. Its subject is the pack, as in those
   * below. The one before stopped working. Which device is a detail, up to SIGNING_FINISHED. An
   * entry without it is about the tablet of the practice, because there was no other one yet.
   */
  SIGNING_CODE_SHOWN,
  /** By somebody who had the code and gave the right answer. They saw it from then on. */
  SIGNING_OPENED,
  /** Unsigned, because something in it is wrong. What it is about is the reason. */
  SIGNING_RETURNED,
  /**
   * Unsigned, after somebody opened it. The reason is a detail, and how many answers were wrong.
   */
  SIGNING_ENDED,
  /**
   * By the visitor, and kept as a file. How is a detail, and whether the person signed whom it is
   * about, or somebody else. An entry without that is from before anybody else could. What became
   * of its Requests has entries of its own.
   */
  SIGNING_FINISHED,
  /**
   * One that was never signed, some time after it was closed, with everything about it and its own
   * History. This says only that there was one: it has no subject.
   */
  REQUEST_DELETED,
  /** The file, by a person of the practice, who got it. */
  SIGNED_FORM_OPENED,
  /**
   * The file isn't what was signed any more, or isn't there. The person or the visitor who wanted
   * it didn't get it. Recorded once.
   */
  SIGNED_FORM_CHANGED,
  /**
   * By a person of the practice, who saw what shows that whoever signed for somebody else is that
   * person and may sign. What it was isn't in the History, because that is about a private person.
   */
  SIGNER_CHECKED,
  /** What was seen is described in other words now. As above. */
  SIGNER_CHECK_CORRECTED,
  /**
   * By a person of the practice, who compared what the practice says about a private person with a
   * photo ID, or with its own file. Which of them is a detail, and never what they saw.
   */
  PRIVATE_PERSON_CHECKED,
  /** They compared it with the other one. As above, with the one before. */
  PRIVATE_PERSON_CHECK_CHANGED,
  /** It was a mistake, so it doesn't count any more. */
  PRIVATE_PERSON_CHECK_WITHDRAWN,
  /** The name or the date of birth was changed, so nobody has compared them any more. */
  PRIVATE_PERSON_CHECK_ENDED,
  /**
   * Something was closed because somebody of the practice doesn't believe that this is the person
   * whom the practice names. So the check ended, for everything else that it was for, too.
   */
  PRIVATE_PERSON_NOT_BELIEVED,
  /**
   * Somebody pressed "Send", so it leaves after some seconds. Its subject is the Request, as in the
   * five below. That it has left is a change of its status.
   */
  SENDING_STARTED,
  /** By somebody of the practice, before it had left. */
  SENDING_UNDONE,
  /** When the seconds were over, something that it needs had ended. What, is the reason. */
  SENDING_STOPPED,
  /**
   * The email to the other business couldn't be delivered, so nobody can send to that address any
   * more. The address itself isn't in the History.
   */
  SENT_EMAIL_CAME_BACK,
  /** Whoever got that email marked it as spam. As above. */
  SENT_EMAIL_MARKED_AS_SPAM,
  /**
   * The email to the other business was given up before it had left, although what it is about is
   * still sent. So the business knows nothing of it.
   */
  SENT_EMAIL_NEVER_LEFT,
  /**
   * The other business gets a reminder on this day. Which one it is since the last sending is a
   * detail. Its subject is the Request, as in the four below.
   */
  REMINDER_MADE,
  /** It wasn't right any more, or couldn't leave in time. So it doesn't count. */
  REMINDER_NEVER_LEFT,
  /** Nothing sends it any more, and it can have arrived. So it counts. */
  REMINDER_UNCLEAR,
  /** Nobody answered in time after the last one. */
  REMINDERS_RAN_OUT,
  /** Nobody answered in time, and the practice sends no reminders. */
  ANSWER_TIME_OVER,
  /**
   * Somebody of the practice wants no reminders until a day, with the day of before when there was
   * one. Never why. Its subject is the Request, as in the three below.
   */
  REMINDERS_PAUSED,
  /** By a person, before the day had come. */
  PAUSE_ENDED,
  /** The other business chose the day of one reminder itself. */
  REMINDER_CHOSEN,
  /** The same link works until a later day. Both days are details. */
  LINK_EXTENDED,
  /** The practice gets an email that says on which day the time of the link is over. */
  LINK_END_WARNED,
  /**
   * The other business had got a request that ended since, and the email that says so couldn't be
   * delivered. So only a call can tell it.
   */
  ENDED_EMAIL_NOT_DELIVERED,
  /**
   * Somebody wants to replace the address that it was sent to. By whichever practice, which nobody
   * may learn from this: so it is by the server, and says the same in every practice. The moment is
   * when the server noticed. Its subject is the Request, as in the two below.
   */
  ADDRESS_ON_HOLD,
  /** The address stays, so everything goes on. */
  ADDRESS_HOLD_ENDED,
  /** The address was replaced, so nothing works any more that was sent to it. */
  ADDRESS_REPLACED,
  /**
   * The Super Admin said that whoever it is for is in the shared list twice, so it goes to the
   * entry that stays. By the server, for each one that wasn't sent yet, before or after the
   * signature. Its subject is the Request.
   */
  RECIPIENT_MERGED,
  /**
   * By the other business, with its link and the code from the email. Its subject is the Request,
   * as in the eight below.
   */
  LINK_OPENED,
  /** In that browser, the link needs no code for some time. How many days is a detail. */
  BROWSER_REMEMBERED,
  /** By a browser that was remembered. Once for each visit. */
  LINK_OPENED_WITHOUT_CODE,
  /** Half as many as lock the link, whoever typed them. Once a day at most. */
  LINK_WRONG_CODES,
  /** After too many wrong codes, whoever typed them. Everything that was open ended with it. */
  LINK_LOCKED,
  /** By a person of the practice. The wrong codes from before don't count any more. */
  LINK_UNLOCKED,
  /** The email with a code for the link couldn't be sent at all. Once a day at most. */
  LINK_CODE_NEVER_LEFT,
  /** The email with a code for the link couldn't be delivered. Recorded once. */
  LINK_CODE_CAME_BACK,
  /** Whoever got that email marked it as spam. As above. */
  LINK_CODE_MARKED_AS_SPAM,
  /**
   * The Old Practice downloaded its copy of what was signed. Its subject is the Request, because
   * the same signature can be for several.
   */
  SIGNED_FORM_COPY_SAVED,
  /**
   * The Old Practice got nothing of what was signed, because the program can't read it or there is
   * no file. That is a mistake of ours, and no sign that anybody changed something. Its subject is
   * the Request. Recorded once for each.
   */
  SIGNED_FORM_NOT_READABLE,
  /**
   * By a Practice Admin. Its subject is the Request, and nothing says which note it was or what it
   * said. That one was added isn't recorded, because the note says it itself.
   */
  NOTE_DELETED,
  /**
   * By the Old Practice, all of them at once. How many files, and whether it said that they are
   * everything or a summary, are details. Its subject is the Request, as below. Neither says
   * anything about a file.
   */
  RECORDS_SENT,
  /**
   * That the practice never received: nobody sent them in time, or the Request ended or was sent
   * again. How many is a detail.
   */
  UNSENT_FILES_DELETED,
  /**
   * After they were sent, some weren't accepted. How many, and for which of a few reasons, are
   * details: one entry for each reason. The sender is asked what to do. As in the four below,
   * nothing says which files.
   */
  FILES_REFUSED,
  /** By the Old Practice, which answered that the others go on without them. How many, as above. */
  FILES_LEFT_OUT,
  /** By the Old Practice, which wants to change what it had sent, so nothing is sent now. */
  FILES_TAKEN_BACK,
  /**
   * By the server. What was sent can't go on, so it isn't sent any more. Why is the reason, and how
   * many files were refused or deleted a detail.
   */
  FILES_RETURNED,
  /**
   * By the Old Practice: it looked into files that nobody else could tell apart, and said that they
   * are about the right person. How many is a detail. Who said it stands beside the History.
   */
  FILES_CONFIRMED,
  /** By the Old Practice, which said that they are about somebody else. They are deleted. */
  FILE_NOT_THEIRS,
  /** By the Old Practice, after it had sent them. They are deleted. */
  SENT_FILE_REMOVED,
  /** Their checks take long, and both sides were told. Once for each time that they were sent. */
  CHECK_DELAYED,
  /**
   * By the server: all that was sent together passed its checks, and the practice has it. How many
   * files is a detail, and how many were left out the number.
   */
  FILES_RECEIVED,
  /** The email with the receipt for that never arrived. Nothing else changes because of it. */
  RECEIPT_NOT_DELIVERED,
  /** By the person. It doesn't count before its first use. Its subject is the person, as below. */
  PASSKEY_ADDED,
  /** The first sign-in with it. From now on it counts. */
  PASSKEY_FIRST_USED,
  /**
   * Two passkeys were used, so the password, the authenticator app, the recovery codes and the
   * remembered computers were removed. How many sessions ended is a detail.
   */
  PASSKEYS_COMPLETE,
  /**
   * By the person, or by the private command. Before two are in use, a new password and a recovery
   * code remove them too. How many, and how many sessions ended with them, are details. A reset has
   * its own entry.
   */
  PASSKEY_REMOVED,
  /**
   * The Super Admin began to act in a practice, in one tab. Its subject is that practice, as in the
   * three below. They belong to the platform, so no practice sees them.
   */
  PRACTICE_HELP_STARTED,
  /** By the person, with "Leave" or by signing out. */
  PRACTICE_HELP_LEFT,
  /**
   * Without that: nobody did anything for some time, the session ended, or the same person began to
   * act in too many at once.
   */
  PRACTICE_HELP_ENDED,
  /** Which page is a detail. Once for each page and visit. */
  PRACTICE_PAGE_SEEN,
  /**
   * By the Super Admin. How many sessions ended and computers were forgotten are details. Why is
   * stored beside the practice, and never in the History. Its subject is the practice, as in the
   * three below, and no practice sees them.
   */
  PRACTICE_SUSPENDED,
  /** For how many days it was suspended is a detail. */
  PRACTICE_SUSPENSION_ENDED,
  /** What is open can still be finished. Why, as above. */
  NEW_REQUESTS_STOPPED,
  NEW_REQUESTS_ALLOWED,
  /**
   * With which somebody can open what is to be signed. Its subject is the pack, as in the next one.
   * The link before stopped working. To which address isn't in the History.
   */
  SIGNING_LINK_EMAILED,
  /** What the provider reported about that email is the reason. Once for each thing it says. */
  SIGNING_LINK_RETURNED,
  /**
   * By a Practice Admin, with the address, which is public. The first time, it was chosen with it.
   * Its subject is the practice, as in the two below.
   */
  PUBLIC_PAGE_SWITCHED_ON,
  /** What visitors had open stops at its next use. The address stays with the practice. */
  PUBLIC_PAGE_SWITCHED_OFF,
  /** By the Super Admin, from outside the practice. The earlier ones go on. */
  PUBLIC_PAGE_ADDRESS_ADDED,
  /** Nothing was changed. Only counted, so it doesn't say which one. */
  PUBLIC_PAGE_ADDRESS_REFUSED,
  /**
   * Somebody of the practice got a link to one received file, which works for a minute. Nobody
   * knows whether all of it arrived. Its number, the round that it came with and its ID are
   * details, and never its name. Its subject is the request.
   */
  FILE_DOWNLOADED,
  /**
   * The email that told the practice of new files never arrived. They are there all the same. Its
   * subject is the request.
   */
  ARRIVAL_EMAIL_NOT_DELIVERED,
  /**
   * By the person: all received files of a request belong to the right person, so every copy was
   * deleted. How many files is a detail, and how many more nobody could confirm, because a virus
   * was found in them. Its subject is the request, as of the two below.
   */
  RECEIVED_FILES_CONFIRMED,
  /**
   * By the server: nobody confirmed files that were received together, and their time was over. How
   * many, how many of those had a virus, and with which time they came, are details.
   */
  UNCONFIRMED_FILES_DELETED,
  /**
   * The email that warned the practice of that never arrived, or the files were deleted without the
   * last one having left, because none could for too long.
   */
  DELETION_WARNING_NOT_DELIVERED,
  /**
   * By somebody of the practice, until a day, which is a detail. So everybody can see who took a
   * call off the list of all. Whom to phone is the choice. Its subject is the request.
   */
  CALL_AGAIN_CHOSEN,
  /**
   * Somebody of the practice says that they told a private person on the phone. What it was about
   * is the choice, one of our own words. Its subject is the request.
   */
  PERSON_TOLD,
  /**
   * By the person: something was missing, so the other business was asked for more files. Never
   * what is missing. Its subject is the request.
   */
  MORE_FILES_ASKED,
  /**
   * What somebody can sign on paper, for one recipient. Which version it was is a detail. Its
   * subject is the request, as in the three below.
   */
  FORM_PRINTED,
  /** The scan of such a paper arrived. Nobody has looked at it yet, and it is no signature. */
  PAPER_FORM_ATTACHED,
  /** A person of the practice got that scan. Its ID is a detail, and never its name. */
  PAPER_FORM_OPENED,
  /**
   * The person of the practice says that the scan can be read, is signed and is the right one. From
   * then on it is what was signed. Its version is a detail, and never who signed it or when.
   */
  PAPER_FORM_CONFIRMED,
  /**
   * By the server: an email to a private person, or to whoever signed for them, was added. What it
   * says is the choice, one of our own words, and for which of the two it is stands beside it. Its
   * address is never here. Its subject is the request, as of the next one.
   */
  PERSON_EMAILED,
  /** That email never left, came back or was marked as spam. Which of these is the reason. */
  PERSON_NOT_EMAILED,
  /**
   * By the person: whose one received file is, when somebody said so about every one and at least
   * one was blocked. The choice is the answer. Which file, and its number among which round, are
   * details, and never its name. Its subject is the request, as of the next one.
   */
  FILE_ANSWERED,
  /** By the server: the days of blocked files were over, so they were deleted. How many. */
  BLOCKED_FILES_DELETED,
  /**
   * An email about blocked files never arrived. For whom it was is the choice. They are blocked all
   * the same.
   */
  BLOCKED_EMAIL_NOT_DELIVERED
}
