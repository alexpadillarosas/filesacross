package com.filesacross.transfers.requests;

import com.filesacross.transfers.requests.FormCopy.Line;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Makes the copy for one Old Practice from the file that {@link SignedFormFile} wrote. It knows
 * exactly that format and takes nothing else: with one sign that it doesn't expect, there is no
 * copy at all. So it can't pass on something about another Old Practice that it didn't recognise.
 *
 * <p>The words come only from the file. The name of the practice or the words of the form can have
 * changed since the signature.
 *
 * <p>The paragraph is found by the entry of the Directory that it was written for. When two entries
 * become one (Story 3.11), a Request can have another entry than its paragraph. That story must
 * keep the match, or the Old Practice gets no copy.
 */
final class SignedFormReader {

  /** It says nothing about the file, because it could be logged. */
  private static final class Unexpected extends RuntimeException {
    private static final long serialVersionUID = 1;

    Unexpected() {
      super("This isn't a form as we write it", null, false, false);
    }
  }

  private final String file;
  private int place;
  private final List<Line> lines = new ArrayList<>();

  private SignedFormReader(String file) {
    this.file = file;
  }

  /**
   * Nothing unless the whole file is as expected, and has exactly one paragraph for this entry.
   *
   * @param content after its hash was compared
   * @param pack that the file must say it belongs to
   * @param entry of the Directory, for whom the copy is
   */
  static Optional<FormCopy> copyFor(byte[] content, UUID pack, UUID entry) {
    try {
      var text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(content)).toString();
      return Optional.of(new SignedFormReader(text).read(pack, entry));
    } catch (CharacterCodingException | Unexpected _) {
      return Optional.empty();
    }
  }

  private FormCopy read(UUID pack, UUID entry) {
    take(SignedFormFile.START);
    paragraph();
    heading();
    details();
    heading();
    // Whoever helps or signs for the Patient.
    if (isNext("<dl>")) {
      details();
      paragraph();
      heading();
    }
    onlyParagraphFor(entry);
    heading();
    do {
      paragraph();
    } while (isNext("<p>"));
    take(SignedFormFile.SIGNATURE);
    must(textUntil("</h2>\n").equals(SignedFormFile.HEADING));
    lines.add(new FormCopy.Heading(SignedFormFile.HEADING));
    who();
    // The question with its answer, in the words of the form.
    detail();
    paragraph();
    if (isNext(SignedFormFile.DRAWING)) {
      drawing();
      must(detail(SignedFormFile.HOW).equals(SignedFormFile.DRAWN));
    } else {
      detail(SignedFormFile.TYPED_NAME);
      detail(SignedFormFile.TICKED);
      must(detail(SignedFormFile.HOW).equals(SignedFormFile.TYPED));
    }
    detail(SignedFormFile.DEVICE);
    detail(SignedFormFile.TIME);
    var signedAt = instantIn(detail(SignedFormFile.UTC));
    must(isAVersion(detail(SignedFormFile.VERSION)));
    // The same on the copies of all Old Practices, so it isn't in any of them.
    must(detail(SignedFormFile.NUMBER).equals(pack.toString()));
    lines.removeLast();
    take(SignedFormFile.END);
    must(place == file.length());
    return new FormCopy(List.copyOf(lines), signedAt);
  }

  private void who() {
    var first = detail();
    if (first.label().equals(SignedFormFile.SIGNED_BY)) {
      var patient = detail(SignedFormFile.SIGNED_FOR);
      detail(SignedFormFile.BORN_OF + patient);
    } else {
      must(first.label().equals(SignedFormFile.NAME));
      detail(SignedFormFile.BORN);
    }
  }

  /** The others are forgotten here, and nothing says that there were any. */
  private void onlyParagraphFor(UUID entry) {
    var seen = new HashSet<String>();
    String own = null;
    do {
      take(SignedFormFile.OLD_PRACTICE);
      var id = textUntil("\">");
      must(isAnId(id) && seen.add(id));
      var text = textUntil("</p>\n");
      if (id.equals(entry.toString())) {
        own = text;
      }
    } while (isNext(SignedFormFile.OLD_PRACTICE));
    must(own != null);
    lines.add(new FormCopy.Paragraph(own));
  }

  private void heading() {
    take("<h2>");
    lines.add(new FormCopy.Heading(textUntil("</h2>\n")));
  }

  private void paragraph() {
    take("<p>");
    lines.add(new FormCopy.Paragraph(textUntil("</p>\n")));
  }

  private void details() {
    take("<dl>\n");
    do {
      take("<dt>");
      var label = textUntil("</dt>\n");
      take("<dd>");
      lines.add(new FormCopy.Detail(label, textUntil("</dd>\n")));
    } while (isNext("<dt>"));
    take("</dl>\n");
  }

  private FormCopy.Detail detail() {
    take("<p><b>");
    var label = textUntil("</b><br />");
    var detail = new FormCopy.Detail(label, textUntil("</p>\n"));
    lines.add(detail);
    return detail;
  }

  private String detail(String label) {
    var detail = detail();
    must(detail.label().equals(label));
    return detail.value();
  }

  /** Only the numbers are kept, and they must be exactly those that make this path. */
  private void drawing() {
    take(SignedFormFile.DRAWING);
    var path = textUntil(SignedFormFile.AFTER_DRAWING);
    var strokes = new ArrayList<List<Integer>>();
    for (var stroke : path.substring(Math.min(1, path.length())).split("M", -1)) {
      var points = new ArrayList<Integer>();
      for (var point : withoutDot(stroke).split("L", -1)) {
        var space = point.indexOf(' ');
        must(space > 0);
        points.add(number(point.substring(0, space)));
        points.add(number(point.substring(space + 1)));
      }
      strokes.add(points);
    }
    try {
      var signature = new DrawnSignature(strokes);
      must(signature.isDrawn() && signature.path().equals(path));
      lines.add(new FormCopy.Drawing(signature));
    } catch (IllegalArgumentException _) {
      throw new Unexpected();
    }
  }

  private static String withoutDot(String stroke) {
    return stroke.endsWith("l0 0") ? stroke.substring(0, stroke.length() - 4) : stroke;
  }

  private static int number(String digits) {
    try {
      return Integer.parseInt(digits);
    } catch (NumberFormatException _) {
      throw new Unexpected();
    }
  }

  private static boolean isAnId(String text) {
    try {
      return UUID.fromString(text).toString().equals(text);
    } catch (IllegalArgumentException _) {
      return false;
    }
  }

  private static boolean isAVersion(String text) {
    var version = number(text);
    return version >= 1 && version <= FormWords.VERSION && Integer.toString(version).equals(text);
  }

  private static Instant instantIn(String text) {
    try {
      var moment = Instant.parse(text);
      must(moment.toString().equals(text));
      return moment;
    } catch (DateTimeException _) {
      throw new Unexpected();
    }
  }

  private boolean isNext(String part) {
    return file.startsWith(part, place);
  }

  private void take(String part) {
    must(isNext(part));
    place += part.length();
  }

  /** What somebody could read there. The next sign that belongs to the format must be this end. */
  private String textUntil(String end) {
    var from = place;
    // A quotation mark ends an attribute, and otherwise it is a part of the text.
    var signs = end.charAt(0) == '"' ? "<>\"" : "<>";
    while (place < file.length() && signs.indexOf(file.charAt(place)) < 0) {
      place++;
    }
    var text = plain(file.substring(from, place));
    take(end);
    return text;
  }

  /** The opposite of what the writer does with these three signs. No other name is known. */
  private static String plain(String escaped) {
    var text = new StringBuilder();
    for (var at = 0; at < escaped.length(); at++) {
      if (escaped.charAt(at) != '&') {
        text.append(escaped.charAt(at));
        continue;
      }
      var end = escaped.indexOf(';', at);
      must(end > 0);
      switch (escaped.substring(at, end + 1)) {
        case "&amp;" -> text.append('&');
        case "&lt;" -> text.append('<');
        case "&gt;" -> text.append('>');
        default -> throw new Unexpected();
      }
      at = end;
    }
    return text.toString();
  }

  private static void must(boolean isAsExpected) {
    if (!isAsExpected) {
      throw new Unexpected();
    }
  }
}
