package com.filesacross.transfers.filecheck;

import com.filesacross.transfers.filecheck.Examination.Depth;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipException;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSArray;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSDictionary;
import org.apache.pdfbox.cos.COSDocument;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.cos.COSObject;
import org.apache.pdfbox.cos.COSObjectKey;
import org.apache.pdfbox.cos.COSStream;
import org.apache.pdfbox.io.IOUtils;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException;

/**
 * Looks into a PDF: whether it is whole and opens without a password, and at every file attached to
 * it, wherever it is named, and that it starts no program. Scripts of forms are ignored. Nothing is
 * drawn, so no fonts are needed.
 */
final class PdfLook {

  /** Programs may write a few bytes after the mark for the end. */
  private static final int LONGEST_REST = 1024;

  private static final String END = "%%EOF";

  /** Things in things. Real ones have a few. */
  private static final int DEEPEST = 200;

  private static final COSName LAUNCH = COSName.getPDFName("Launch");
  private static final COSName EMBEDDED = COSName.getPDFName("EmbeddedFile");
  private static final COSName FLATE = COSName.getPDFName("FlateDecode");
  private static final COSName FLATE_SHORT = COSName.getPDFName("Fl");
  private static final COSName PREDICTOR = COSName.getPDFName("Predictor");
  private static final List<COSName> NAMES =
      List.of(
          COSName.getPDFName("UF"),
          COSName.getPDFName("F"),
          COSName.getPDFName("DOS"),
          COSName.getPDFName("Mac"),
          COSName.getPDFName("Unix"));

  private final Examination examination;
  private final Unpacking unpacking;
  private final ZipsAtEnd zips;

  /** The object with the content of each attached file, and its name or "". */
  private final Map<COSObjectKey, String> attached = new LinkedHashMap<>();

  /** Attached files whose list is an object of its own. */
  private final List<Elsewhere> elsewhere = new ArrayList<>();

  /** Those that say themselves that they are attached. A name for one can still follow. */
  private final List<COSObjectKey> unnamed = new ArrayList<>();

  private record Elsewhere(List<String> names, COSObjectKey files) {}

  PdfLook(Examination examination, Unpacking unpacking, ZipsAtEnd zips) {
    this.examination = examination;
    this.unpacking = unpacking;
    this.zips = zips;
  }

  void look(Path file, Depth depth) {
    checkEnd(file);
    try {
      try (var document = open(file)) {
        if (document.getNumberOfPages() < 1) {
          throw new RefusedException(Why.DAMAGED);
        }
        find(document.getDocument(), document.isEncrypted());
      }
      if (!attached.isEmpty() || !elsewhere.isEmpty() || !unnamed.isEmpty()) {
        // Read anew, because nothing of the first look is kept.
        try (var document = open(file)) {
          for (var one : elsewhere) {
            if (read(document.getDocument(), one.files()) instanceof COSDictionary files) {
              note(one.names(), files);
            }
          }
          unnamed.forEach(key -> attached.putIfAbsent(key, ""));
          for (var one : attached.entrySet()) {
            lookAt(document.getDocument(), one.getKey(), one.getValue(), depth);
          }
        }
      }
    } catch (InvalidPasswordException _) {
      throw new RefusedException(Why.PASSWORD);
    } catch (RefusedException | DiskException e) {
      throw e;
    } catch (IOException | RuntimeException _) {
      // PDFBox also stumbles over damaged files in ways that nobody planned.
      if (unpacking.isDiskFull()) {
        throw new DiskException();
      }
      throw new RefusedException(Why.DAMAGED);
    } catch (StackOverflowError _) {
      throw new RefusedException(Why.NOT_SCANNABLE);
    }
  }

  /** What it needs besides the memory goes to the folder of this program. */
  private static PDDocument open(Path file) throws IOException {
    return Loader.loadPDF(file.toFile(), IOUtils.createTempFileOnlyStreamCache());
  }

  /** PDFBox repairs a file that was cut off, and says nothing about the pages that are missing. */
  private static void checkEnd(Path file) {
    try (var reading = Reading.of(file)) {
      var length = (int) Math.min(LONGEST_REST, reading.size());
      var end =
          new String(
              reading.goTo(reading.size() - length).bytes(length), StandardCharsets.ISO_8859_1);
      if (!end.contains(END)) {
        throw new RefusedException(Why.DAMAGED);
      }
    }
  }

  /**
   * Every object of the file, and not only what the pages lead to. Each is forgotten at once, so
   * that a file with very many needs little memory. In the order of their places, because PDFBox
   * reads a stream of objects as a whole, and keeps each of them until somebody asks for it.
   */
  private void find(COSDocument document, boolean isEncrypted) {
    var keys = new ArrayList<>(document.getXrefTable().keySet());
    keys.sort(Comparator.comparingLong(document.getXrefTable()::get));
    for (var key : keys) {
      var content = read(document, key);
      if (isEncrypted && content instanceof COSStream stream) {
        // PDFBox has written it to the disk without its protection. Two can name the same bytes, so
        // the size of the file is no limit for that.
        unpacking.countBytes(stream.getLength());
      }
      if (content instanceof COSStream stream && EMBEDDED.equals(stream.getItem(COSName.TYPE))) {
        unnamed.add(key);
      }
      find(content, 0);
      if (canBeForgotten(content)) {
        document.getObjectFromPool(key).setToNull();
      }
    }
  }

  /**
   * PDFBox only writes to its log when it can't read an object, and goes on without it. Other
   * programs can still read it, so nobody would know what is in it. One that says that it is
   * nothing is something else here.
   */
  private COSBase read(COSDocument document, COSObjectKey key) {
    var content = document.getObjectFromPool(key).getObject();
    if (content == null) {
      if (unpacking.isDiskFull()) {
        throw new DiskException();
      }
      throw new RefusedException(Why.DAMAGED);
    }
    return content;
  }

  /** Numbers say how long other objects are, and some streams hold other objects. */
  private static boolean canBeForgotten(COSBase content) {
    return content instanceof COSArray
        || content instanceof COSDictionary dictionary
            && !COSName.OBJ_STM.equals(dictionary.getItem(COSName.TYPE));
  }

  private void find(COSBase content, int depth) {
    if (depth > DEEPEST) {
      throw new RefusedException(Why.NOT_SCANNABLE);
    }
    if (content instanceof COSDictionary dictionary) {
      // Of an action, and also when this word is an object of its own.
      if (LAUNCH.equals(dictionary.getDictionaryObject(COSName.S))) {
        throw new RefusedException(Why.NOT_ACCEPTED);
      }
      var files = dictionary.getItem(COSName.EF);
      if (files instanceof COSObject named) {
        elsewhere.add(new Elsewhere(namesOf(dictionary), named.getKey()));
      } else if (files instanceof COSDictionary each) {
        note(namesOf(dictionary), each);
      }
      findAll(dictionary.getValues(), depth);
    } else if (content instanceof COSArray array) {
      findAll(array.toList(), depth);
    }
  }

  private void findAll(Collection<? extends COSBase> contents, int depth) {
    for (var content : contents) {
      // What is only named here has a turn of its own.
      if (!(content instanceof COSObject)) {
        find(content, depth + 1);
      }
    }
  }

  /** Every name that a program could show must say the same kind. */
  private List<String> namesOf(COSDictionary description) {
    var names = new ArrayList<String>();
    for (var key : NAMES) {
      var name = description.getString(key);
      if (name != null && !name.isEmpty()) {
        names.add(name.replace('\\', '/'));
      }
    }
    if (names.stream().map(examination::kindOf).distinct().count() > 1) {
      throw new RefusedException(Why.WRONG_KIND, names.getFirst());
    }
    return names;
  }

  private void note(List<String> names, COSDictionary files) {
    var name = names.isEmpty() ? "" : names.getFirst();
    for (var key : NAMES) {
      var content = files.getItem(key);
      if (content instanceof COSObject named) {
        var before = attached.putIfAbsent(named.getKey(), name);
        if (before != null && !Kind.ofName(before).equals(Kind.ofName(name))) {
          throw new RefusedException(Why.WRONG_KIND, nullIfEmpty(name));
        }
      } else if (content != null) {
        // The content of a file is always an object of its own.
        throw new RefusedException(Why.DAMAGED, nullIfEmpty(name));
      }
    }
  }

  private void lookAt(COSDocument document, COSObjectKey key, String name, Depth depth) {
    if (!(read(document, key) instanceof COSStream stream)) {
      throw new RefusedException(Why.DAMAGED, nullIfEmpty(name));
    }
    examination.countAttached(depth);
    try (var piece = unpacking.begin()) {
      try {
        unpack(stream, piece);
      } catch (RefusedException e) {
        throw new RefusedException(e.why(), nullIfEmpty(name));
      }
      var file = piece.finish();
      if (name.isEmpty()) {
        examination.lookInsideUnnamed(file, depth);
      } else {
        examination.lookInside(file, name, depth);
      }
      zips.accept(file);
    }
  }

  private static String nullIfEmpty(String name) {
    return name.isEmpty() ? null : name;
  }

  /**
   * PDFBox would unpack all of it into the memory first. So this is done here, for the one way that
   * programs use.
   */
  private static void unpack(COSStream stream, Unpacking.Piece piece) {
    var isPacked = isPacked(stream);
    try (var raw = stream.createRawInputStream();
        InputStream content = isPacked ? new InflaterInputStream(raw) : raw) {
      var buffer = new byte[1 << 16];
      for (var count = content.read(buffer); count >= 0; count = content.read(buffer)) {
        piece.write(buffer, count);
      }
    } catch (ZipException | EOFException _) {
      throw new RefusedException(Why.DAMAGED);
    } catch (IOException _) {
      throw new DiskException();
    }
  }

  private static boolean isPacked(COSStream stream) {
    var filters = stream.getFilters();
    if (filters instanceof COSArray several && several.size() <= 1) {
      filters = several.size() == 0 ? null : several.getObject(0);
    }
    if (filters == null) {
      return false;
    }
    var settings = stream.getDictionaryObject(COSName.DECODE_PARMS, COSName.DP);
    if (settings instanceof COSArray several && several.size() == 1) {
      settings = several.getObject(0);
    }
    var isPlain =
        !(settings instanceof COSDictionary dictionary) || dictionary.getInt(PREDICTOR, 1) == 1;
    if (!isPlain || !filters.equals(FLATE) && !filters.equals(FLATE_SHORT)) {
      throw new RefusedException(Why.NOT_SCANNABLE);
    }
    return true;
  }
}
