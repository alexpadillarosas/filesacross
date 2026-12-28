package com.filesacross.core.email;

import java.util.List;

/** What became of words that somebody wants for an email. */
public sealed interface WordsResult {

  /** They count for every email that is made from now on. */
  record Saved(ShownWords now) implements WordsResult {}

  /** As somebody would read it, with invented values. Nothing was saved. */
  record Preview(String subject, String body) implements WordsResult {}

  /** Nothing was saved. Everything that is wrong, in the order of the email. */
  record Wrong(List<WrongWords> wrong) implements WordsResult {}

  /** Somebody else changed them since the page showed them. */
  record ChangedMeanwhile() implements WordsResult {}
}
