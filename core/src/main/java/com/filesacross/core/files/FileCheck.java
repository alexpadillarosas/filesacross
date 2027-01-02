package com.filesacross.core.files;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;

/**
 * Our own look into a file that the scanner passed (AD-8). Another program does it, with nothing
 * but that one file. Only {@link CheckWork} uses this, never inside a transaction, and for one file
 * at a time.
 */
public interface FileCheck {

  /**
   * One file, and what may come out of it, over everything in it together.
   *
   * @param storedName as the store calls it
   * @param tag which object of that name
   * @param kind what its name says
   * @param inside the kinds that can be in it
   * @param searchedPages of a PDF, and the letters of one page, that are read for the comparison.
   *     With no pages, no PDF is searched, and everything else is compared
   * @param dots that a picture can have
   * @param wanted whom all of it must be about, or null when that isn't compared
   */
  record Question(
      UUID storedName,
      String tag,
      long size,
      FileKind kind,
      Set<FileKind> inside,
      long unpackedSize,
      int unpackedFiles,
      int unpackedLevels,
      Duration time,
      int searchedPages,
      int searchedLetters,
      long dots,
      Wanted wanted) {

    /** Nothing that names the file or the person. */
    @Override
    public String toString() {
      return "Question " + kind + " " + size;
    }
  }

  /** What came of it. In each case nothing of the file is on the disk any more. */
  sealed interface Answer {

    /**
     * @param compared null when nothing was compared
     */
    record Passed(Compared compared) implements Answer {}

    /**
     * @param inner the name of the file in it that is the reason, or null. It comes from the file,
     *     so it isn't clean
     */
    record Refused(RefusedWhy why, String inner) implements Answer {

      @Override
      public String toString() {
        return "Refused " + why;
      }
    }

    /** Its time was over. With more time it would be the same, or nearly. */
    record TimeOver() implements Answer {}

    /** The program began and ended without an answer, or with one that isn't any. */
    record Nothing() implements Answer {}

    /** There is no room for this one on the disk. A smaller one can still fit. */
    record NoRoom() implements Answer {}

    /** It never began, because something that every file needs is away. */
    record NotNow() implements Answer {}
  }

  /**
   * Ends whatever an earlier server had begun, and leaves nothing of it on the disk.
   *
   * @return false when nobody can say so
   */
  boolean endAll();

  /** After so long, none can still be at work, whatever became of the question. */
  Duration longest();

  /**
   * @throws com.filesacross.core.TemporarilyUnavailableException when nobody knows whether the
   *     program still runs
   */
  Answer look(Question question);
}
