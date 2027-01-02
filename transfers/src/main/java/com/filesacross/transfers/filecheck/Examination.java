package com.filesacross.transfers.filecheck;

import java.nio.file.Path;

/**
 * Looks into one file and everything in it. It ends with the first thing that isn't accepted: one
 * such file refuses all of it.
 */
final class Examination {

  /**
   * How deep a file lies.
   *
   * @param zips around it
   * @param attached how many files around it have it, or the next one, attached
   */
  record Depth(int zips, int attached) {
    static final Depth OUTSIDE = new Depth(0, 0);
  }

  private final Limits limits;
  private final Unpacking unpacking;

  /** With whom the content is compared, or null. */
  private final Comparison comparison;

  private final PdfSearch search;

  Examination(Limits limits, Path folder) {
    this(limits, folder, null, null);
  }

  /**
   * @param wanted whom all of it must be about, or null when that isn't compared
   * @param searched how far the text of PDFs is read for that
   */
  Examination(Limits limits, Path folder, Wanted wanted, PdfSearch.Limits searched) {
    this.limits = limits;
    this.unpacking = new Unpacking(folder, limits);
    this.comparison = wanted == null ? null : new Comparison(wanted);
    this.search = wanted == null ? null : new PdfSearch(wanted, searched, limits.bytes());
  }

  /**
   * @param kind what the name says
   * @return what came of the comparison, or null without one
   * @throws RefusedException unless all of it is accepted
   */
  Compared look(Path file, Kind kind) {
    look(file, kind, Depth.OUTSIDE);
    return comparison == null ? null : comparison.result();
  }

  /**
   * @param name as it stands in the file around it
   * @throws RefusedException with that name
   */
  void lookInside(Path file, String name, Depth depth) {
    try {
      look(file, kindOf(name), depth);
    } catch (RefusedException e) {
      // The outer one can be taken out. What is in it doesn't help the sender.
      throw new RefusedException(e.why(), name);
    }
  }

  /** What a name inside a file says. Whatever isn't accepted is refused before it is unpacked. */
  Kind kindOf(String name) {
    return Kind.ofName(name)
        .filter(limits.accepted()::contains)
        .orElseThrow(() -> new RefusedException(Why.NOT_ACCEPTED, name));
  }

  /**
   * One without a name. Only its content says what it is.
   *
   * @throws RefusedException without a name
   */
  void lookInsideUnnamed(Path file, Depth depth) {
    var kind = Kind.ofContent(Reading.beginning(file)).filter(limits.accepted()::contains);
    try {
      look(file, kind.orElseThrow(() -> new RefusedException(Why.NOT_ACCEPTED)), depth);
    } catch (RefusedException e) {
      throw new RefusedException(e.why());
    }
  }

  private void look(Path file, Kind kind, Depth depth) {
    var real = Kind.ofContent(Reading.beginning(file));
    if (real.isEmpty() || real.get() != kind) {
      throw new RefusedException(Why.WRONG_KIND);
    }
    var zips = kind == Kind.ZIP ? null : ZipsAtEnd.of(file);
    if (zips != null && (kind == Kind.PDF ? zips.areOthers() : zips.areThere())) {
      throw new RefusedException(Why.WRONG_KIND);
    }
    switch (kind) {
      case PDF -> {
        new PdfLook(this, unpacking, zips).look(file, attached(depth));
        if (zips.areThere()) {
          throw new RefusedException(Why.WRONG_KIND);
        }
        if (comparison != null && comparison.dependsOnText()) {
          comparison.addText(search.look(file));
        }
      }
      case XML -> new XmlLook(this, unpacking, comparison).look(file, attached(depth));
      case PNG, JPG, TIFF -> {
        PictureLook.look(file, kind, limits.dots());
        if (comparison != null) {
          comparison.add(Compared.NOT_READABLE);
        }
      }
      case ZIP -> {
        if (depth.zips() >= limits.levels()) {
          throw new RefusedException(Why.TOO_MUCH);
        }
        new ZipLook(this, unpacking).look(file, new Depth(depth.zips() + 1, depth.attached()));
      }
    }
  }

  private static Depth attached(Depth depth) {
    return new Depth(depth.zips(), depth.attached() + 1);
  }

  /** Before something attached is unpacked. */
  void countAttached(Depth depth) {
    if (depth.attached() > limits.levels()) {
      throw new RefusedException(Why.TOO_MUCH);
    }
    unpacking.countFile();
  }
}
