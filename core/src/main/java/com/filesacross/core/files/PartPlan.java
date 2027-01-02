package com.filesacross.core.files;

/**
 * How a file is cut into parts. Each one is sent alone, so after a lost connection only the parts
 * that were on their way are sent again.
 */
final class PartPlan {

  /**
   * Of a new file. The store takes no smaller part than 5 MB, except as the last one. The helper
   * that signs parts (infra/server/bin/upload-one) refuses a longer one. Each file keeps the size
   * that it began with, so another number here disturbs none that is under way.
   */
  static final int PART = 16 * 1024 * 1024;

  private PartPlan() {}

  static int count(long size, int part) {
    return Math.toIntExact((size + part - 1) / part);
  }

  /**
   * @param number from 1 on
   */
  static int length(long size, int part, int number) {
    return Math.toIntExact(Math.min(part, size - (number - 1L) * part));
  }
}
