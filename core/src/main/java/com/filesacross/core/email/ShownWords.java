package com.filesacross.core.email;

import java.util.List;

/**
 * The words of one kind of email, for whoever may change them.
 *
 * @param version of the newest ones, or 0 when nobody ever changed them
 * @param now what emails say
 * @param isStandard whether these are the words that the program brings
 * @param doesFit whether the newest version can be used. When a release changed the fields or the
 *     sentences, the standard words are used instead
 * @param sentences that must stay as they are
 */
public record ShownWords(
    Template template,
    int version,
    EmailText now,
    boolean isStandard,
    boolean doesFit,
    EmailText standard,
    List<Field> fields,
    List<String> sentences) {}
