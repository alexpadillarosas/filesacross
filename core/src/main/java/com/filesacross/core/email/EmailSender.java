package com.filesacross.core.email;

/**
 * Hands one email to a provider. Only {@link EmailWorker} uses it. It calls another service, so
 * never inside a transaction.
 */
public interface EmailSender {

  /**
   * @param from always the one {@link SendingAddress}
   * @param text plain text. It can hold a secret link, so it belongs in no log
   */
  record Email(String from, String to, String subject, String text) {}

  /**
   * @return the ID that the provider gives it, which its reports name
   * @throws com.filesacross.core.TemporarilyUnavailableException when the provider can't be used
   *     now, or when it is unknown whether it was accepted
   * @throws EmailRefusedException when exactly this email isn't accepted
   */
  String send(Email email);
}
