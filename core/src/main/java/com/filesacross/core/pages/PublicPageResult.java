package com.filesacross.core.pages;

import java.time.Instant;

/** What became of switching a public page on or off, or of adding an address. */
public sealed interface PublicPageResult {

  /** Also when it was so already, by a try whose answer was lost. */
  record Done(PublicPageOverview page) implements PublicPageResult {}

  /** This server has no public pages yet. */
  record PagesClosed() implements PublicPageResult {}

  /** The page showed something else. Nothing was changed. */
  record ChangedMeanwhile() implements PublicPageResult {}

  /**
   * @param isMisshapen whether no address can be like this. Otherwise it is taken, too much like a
   *     taken one, or reserved, and nobody learns which
   * @param proposal one that is free at this moment, or null when there is none
   */
  record AddressRefused(boolean isMisshapen, String proposal) implements PublicPageResult {}

  /** One of the same practice is so much like it that it opens the page. Nothing was changed. */
  record OpensAlready() implements PublicPageResult {}

  /**
   * Too many addresses were refused.
   *
   * @param nextAt when another one can be tried
   */
  record Limit(Instant nextAt) implements PublicPageResult {}
}
