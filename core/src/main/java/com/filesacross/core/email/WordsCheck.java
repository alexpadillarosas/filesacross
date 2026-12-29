package com.filesacross.core.email;

import com.filesacross.core.names.TypedName;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Whether words can be used for an email: when somebody saves them, for the preview, and each time
 * that an email is made of them (AD-9). It names everything that is wrong at once.
 */
final class WordsCheck {

  /** Also in the database. */
  static final int LONGEST_SUBJECT = 150;

  static final int LONGEST_BODY = 5000;

  /** Of one field in one part, so that no email gets very long with a long name. */
  private static final int MOST_OF_A_FIELD = 5;

  /** One after the other. */
  private static final int MOST_EMPTY_LINES = 2;

  private static final int LONGEST_WORD_SHOWN = 60;

  private final Template template;
  private final List<String> sentences;
  private final boolean canBeBold;
  private final Map<Field, Integer> inSubject = new EnumMap<>(Field.class);
  private final Map<Field, Integer> inBody = new EnumMap<>(Field.class);
  private final List<WrongWords> wrong = new ArrayList<>();

  private WordsCheck(Template template, Letter.Words words) {
    this.template = template;
    this.sentences = words.sentences(template);
    // Only this kind of email also leaves as HTML.
    this.canBeBold = template == Template.REQUEST;
  }

  /**
   * @param words the standard ones, with the sentences that must stay
   * @param wanted after {@link EmailText#cleaned}
   */
  static List<WrongWords> of(Template template, Letter.Words words, EmailText wanted) {
    var check = new WordsCheck(template, words);
    check.part(EmailPart.SUBJECT, wanted.subject(), LONGEST_SUBJECT, check.inSubject);
    check.part(EmailPart.BODY, wanted.body(), LONGEST_BODY, check.inBody);
    // Without its words, everything else is missing too.
    if (check.wrong.stream()
        .noneMatch(
            one -> one.problem() == WordsProblem.EMPTY || one.problem() == WordsProblem.TOO_LONG)) {
      check.whole(wanted);
    }
    return check.wrong.stream().distinct().toList();
  }

  private void add(WordsProblem problem, EmailPart part, String what) {
    wrong.add(new WrongWords(problem, part, what));
  }

  private void part(EmailPart part, String text, int longest, Map<Field, Integer> fields) {
    // What is left when every field that can be empty is.
    if (withAndWithout(text).getLast().isBlank()) {
      add(WordsProblem.EMPTY, part, null);
      return;
    }
    if (text.length() > longest) {
      add(WordsProblem.TOO_LONG, part, null);
      // Whatever else is wrong in it, nobody corrects that before.
      return;
    }
    if (part == EmailPart.SUBJECT && text.indexOf('\n') >= 0) {
      add(WordsProblem.LINE_BREAK, part, null);
    }
    if (text.indexOf('<') >= 0 || text.indexOf('>') >= 0) {
      add(WordsProblem.ANGLE_BRACKET, part, null);
    }
    if (TypedName.hasUnseen(text) || text.codePoints().anyMatch(WordsCheck::isUnseen)) {
      add(WordsProblem.UNSEEN_CHARACTER, part, null);
    }
    fields(part, text, fields);
    // Our own address stands in one of the sentences.
    var typed = text;
    for (var sentence : sentences) {
      typed =
          anywhere(sentence)
              .matcher(typed)
              .replaceAll(found -> Matcher.quoteReplacement(withoutAddress(found.group())));
    }
    // What stands beside a field that is empty comes together.
    for (var one : withAndWithout(typed)) {
      addresses(part, one);
      if (one.contains("=?")) {
        add(WordsProblem.ENCODED_WORD, part, null);
      }
      if (hasWrongStars(part, one)) {
        add(WordsProblem.STARS, part, null);
      }
      if (hasManyEmptyLines(one)) {
        add(WordsProblem.TOO_MANY_EMPTY_LINES, part, null);
      }
    }
  }

  /** As it is, and with each choice of the fields that can be empty. The last one has none. */
  private static List<String> withAndWithout(String text) {
    var all = new ArrayList<>(List.of(text));
    for (var field : Field.values()) {
      if (field.canBeEmpty()) {
        all.addAll(all.stream().map(one -> one.replace("{" + field + "}", "")).toList());
      }
    }
    return all;
  }

  /** The sentence, wherever its lines end. */
  private static Pattern anywhere(String sentence) {
    return Pattern.compile(
        Stream.of(sentence.split("\\s+")).map(Pattern::quote).collect(Collectors.joining("\\s+")));
  }

  private static boolean hasManyEmptyLines(String text) {
    var empty = 0;
    for (var line : text.split("\n", -1)) {
      empty = line.isBlank() ? empty + 1 : 0;
      if (empty > MOST_EMPTY_LINES) {
        return true;
      }
    }
    return false;
  }

  private static boolean isUnseen(int character) {
    return switch (Character.getType(character)) {
      case Character.CONTROL -> character != '\n';
      case Character.FORMAT,
          Character.PRIVATE_USE,
          Character.SURROGATE,
          Character.UNASSIGNED,
          Character.LINE_SEPARATOR,
          Character.PARAGRAPH_SEPARATOR ->
          true;
      case Character.SPACE_SEPARATOR -> character != ' ';
      default -> false;
    };
  }

  private void fields(EmailPart part, String text, Map<Field, Integer> found) {
    var at = 0;
    while (at < text.length()) {
      var sign = text.charAt(at);
      if (sign == '}') {
        add(WordsProblem.LONE_BRACE, part, null);
      }
      if (sign != '{') {
        at++;
        continue;
      }
      var end = text.indexOf('}', at);
      var next = text.indexOf('{', at + 1);
      if (end < 0 || next >= 0 && next < end) {
        add(WordsProblem.LONE_BRACE, part, null);
        at++;
        continue;
      }
      field(part, text, at, end, found);
      at = end + 1;
    }
    found.forEach((field, count) -> {
      // A long name again and again makes a subject that nobody could send.
      var isNameInSubject = part == EmailPart.SUBJECT && field == Field.PRACTICE_NAME;
      if (count > (isNameInSubject ? 1 : MOST_OF_A_FIELD)) {
        add(WordsProblem.FIELD_TOO_OFTEN, part, field.name());
      }
    });
  }

  private void field(EmailPart part, String text, int start, int end, Map<Field, Integer> found) {
    var name = text.substring(start + 1, end);
    var known = List.of(Field.values()).stream().filter(one -> one.name().equals(name)).findFirst();
    if (known.isEmpty()) {
      add(WordsProblem.UNKNOWN_FIELD, part, shortened(name));
      return;
    }
    var field = known.get();
    if (!field.isFor(template.audience())) {
      add(WordsProblem.FIELD_NOT_FOR_READERS, part, name);
      return;
    }
    if (!template.fields().contains(field)) {
      add(WordsProblem.UNKNOWN_FIELD, part, name);
      return;
    }
    found.merge(field, 1, Integer::sum);
    var before = start == 0 ? '\n' : text.charAt(start - 1);
    var after = end + 1 == text.length() ? '\n' : text.charAt(end + 1);
    if (field == Field.PRACTICE_NAME
        && (" \n(\"'}".indexOf(before) < 0 || " \n.,;:!?)\"'".indexOf(after) < 0)) {
      add(WordsProblem.NAME_NOT_FREE, part, name);
    }
    if ((field == Field.LINK || field == Field.UPLOAD_LINK) && (before != '\n' || after != '\n')) {
      add(WordsProblem.LINK_NOT_ALONE, part, name);
    }
  }

  /** A dot between two characters of a word makes a link in many mail programs, also a wide one. */
  private void addresses(EmailPart part, String typed) {
    var read = Normalizer.normalize(typed, Normalizer.Form.NFKC).replace('\u3002', '.');
    for (var word : read.split("\\s+")) {
      if (isLikeAnAddress(word)) {
        add(WordsProblem.WEB_ADDRESS, part, shortened(word));
      }
    }
  }

  private static boolean isLikeAnAddress(String word) {
    for (var at = 0; at + 1 < word.length(); at++) {
      var sign = word.charAt(at);
      var next = word.charAt(at + 1);
      var isAfterDot = next == '{' || next == '%' || next == '_' || Character.isLetterOrDigit(next);
      if (sign == '.' && (isAfterDot || Character.isSurrogate(next))
          || isSlash(sign) && isSlash(next)
          || sign == ':' && isSlash(next)) {
        return true;
      }
    }
    return word.indexOf('@') >= 0;
  }

  private static boolean isSlash(char sign) {
    return sign == '/' || sign == '\\';
  }

  private static String withoutAddress(String sentence) {
    var kept = new StringBuilder();
    for (var at = 0; at < sentence.length(); at++) {
      var isInside =
          at + 1 < sentence.length() && Character.isLetterOrDigit(sentence.charAt(at + 1));
      if (sentence.charAt(at) != '.' || !isInside) {
        kept.append(sentence.charAt(at));
      }
    }
    return kept.toString();
  }

  /** A whole line can be bold, and nothing else has two stars, or could get them from a name. */
  private boolean hasWrongStars(EmailPart part, String text) {
    return text.lines()
        .anyMatch(line -> {
          var isBold =
              canBeBold
                  && part == EmailPart.BODY
                  && line.length() > 4
                  && line.startsWith("**")
                  && line.endsWith("**");
          var inside = isBold ? line.substring(2, line.length() - 2) : line;
          return inside.contains("**")
              || inside.contains("*{")
              || inside.contains("}*")
              || isBold && (inside.startsWith("*") || inside.endsWith("*"))
              || isBold && (inside.startsWith("{") || inside.endsWith("}"));
        });
  }

  private void whole(EmailText wanted) {
    for (var field : template.fields().stream().sorted().toList()) {
      var isInSubject = inSubject.containsKey(field);
      if (field.isSecret()) {
        if (isInSubject || inBody.getOrDefault(field, 0) != 1) {
          add(WordsProblem.SECRET_NOT_ONCE, EmailPart.BODY, field.name());
        }
      } else if (!isInSubject && !inBody.containsKey(field)) {
        add(WordsProblem.FIELD_MISSING, null, field.name());
      }
    }
    var body = onOneLine(wanted.body());
    for (var sentence : sentences) {
      if (!body.contains(onOneLine(sentence))) {
        add(WordsProblem.SENTENCE_MISSING, EmailPart.BODY, sentence);
      }
    }
  }

  /** Where a line ends doesn't matter. */
  private static String onOneLine(String text) {
    return String.join(" ", text.strip().split("\\s+"));
  }

  private static String shortened(String word) {
    return word.codePointCount(0, word.length()) <= LONGEST_WORD_SHOWN
        ? word
        : word.substring(0, word.offsetByCodePoints(0, LONGEST_WORD_SHOWN));
  }
}
