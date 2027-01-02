package com.filesacross.transfers.requests;

import java.util.UUID;

/** What whoever opened an emailed link gets for a date of birth. */
public sealed interface EmailedAnswer {

  /**
   * @param session the token that the browser gets, and that nobody sees again
   * @param form names the link from now on
   * @param shown with the form in it
   */
  record Opened(String session, UUID form, FormAnswer.Open shown) implements EmailedAnswer {}

  /** What was typed can't be read as a date, so it was no try. */
  record NotADate() implements EmailedAnswer {}

  record WrongDate() implements EmailedAnswer {}

  /** Too many wrong dates of birth were given, now or before. */
  record Locked() implements EmailedAnswer {}

  /** It opens nothing. Nobody is told why, or whether it ever did. */
  record Over() implements EmailedAnswer {}
}
