package com.filesacross.core.files;

/**
 * What a file is for, which says where it goes (AD-7). The names are stored. Logos will follow with
 * the story that needs them.
 */
public enum FilePurpose {
  /** Made by the server itself, so nothing in it has to be scanned. */
  SIGNED_FORM(Place.EVIDENCE),
  /** The same, for what somebody got who sent files. */
  RECEIPT(Place.EVIDENCE),
  /**
   * The scan of a form that somebody signed on paper. It came through every check as it arrived.
   */
  PAPER_FORM(Place.EVIDENCE);

  /** Each is a store with its own key and its own rules. */
  public enum Place {
    EVIDENCE
  }

  private final Place place;

  FilePurpose(Place place) {
    this.place = place;
  }

  Place place() {
    return place;
  }
}
