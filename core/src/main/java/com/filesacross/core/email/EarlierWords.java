package com.filesacross.core.email;

import java.time.Instant;

/**
 * One version of the words of an email.
 *
 * @param by the name of whoever saved it, or else the email. Null when nobody is known
 * @param text null when it says that the standard words count
 */
public record EarlierWords(int version, Instant at, String by, EmailText text) {}
