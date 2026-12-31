package com.filesacross.core.email;

import java.util.List;

/** What the provider reports about emails that it accepted. */
public interface EmailReports {

  /** Later ones stand above earlier ones, because reports can come in any order. */
  enum Kind {
    /** Not delivered yet. The provider still tries. */
    DELAYED,
    DELIVERED,
    /**
     * Accepted, and then never tried: because of something in our email, or because the address is
     * on a list that the provider keeps itself. That is no proof that the address is wrong.
     */
    NOT_TRIED,
    /**
     * Given up, also some time after it seemed to be delivered: a full mailbox, a blocked address
     * or a refused message.
     */
    RETURNED,
    /** Given up, because there is no such mailbox. */
    NO_MAILBOX,
    /** The person marked it as spam. */
    COMPLAINT
  }

  /**
   * @param messageId from {@link EmailSender#send}
   * @param receipt with which the report is removed
   */
  record Report(String messageId, Kind kind, String receipt) {}

  /** Some that wait. One that isn't removed comes again later. */
  List<Report> next();

  void remove(Report report);
}
