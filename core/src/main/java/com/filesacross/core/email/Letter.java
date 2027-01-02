package com.filesacross.core.email;

import com.filesacross.core.gate.Role;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * An email with everything filled in except its link or code, which is only added when it is sent.
 *
 * @param body plain text, with the name of the secret field, such as "{LINK}", in its place, when
 *     the template has one
 */
public record Letter(Template template, String subject, String body) {

  static final Words OURS = Words.beside(Letter.class, "en-AU.properties");
  private static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.forLanguageTag("en-AU"));
  private static final DateTimeFormatter MOMENT =
      DateTimeFormatter.ofPattern("d MMMM yyyy, h:mm a zzzz", Locale.forLanguageTag("en-AU"));
  private static final Pattern PLACE = Pattern.compile("\\{([A-Z_]+)}");

  /** Also as a wide or small character, which a mail program could read as the same. */
  private static final Pattern LINK_START = Pattern.compile("[:\uFE13\uFE55\uFF1A][/\uFF0F]{2}");

  /** Two or more stars make a line bold in some emails, so nobody can type them. */
  private static final Pattern STARS = Pattern.compile("\\*{2,}");

  /**
   * How an encoded word begins (RFC 2047). A mail program would show what is hidden in it, such as
   * a link, in the subject or as the sender.
   */
  private static final String ENCODED_START = "=?";

  /** Words from a file, with a subject and a body for each template. */
  public record Words(Properties lines) {

    /**
     * @param owner a class of the module that the file belongs to, in the same package
     */
    public static Words beside(Class<?> owner, String file) {
      var lines = new Properties();
      try (var words =
          new InputStreamReader(owner.getResourceAsStream(file), StandardCharsets.UTF_8)) {
        lines.load(words);
      } catch (IOException e) {
        throw new UncheckedIOException(e);
      }
      return new Words(lines);
    }

    public String line(String name) {
      var words = lines.getProperty(name);
      if (words == null) {
        throw new IllegalStateException("There are no words for " + name);
      }
      return words;
    }

    /** The standard words of this kind of email. */
    public EmailText text(Template template) {
      return EmailText.cleaned(line(template + ".subject"), line(template + ".body"));
    }

    /**
     * Those that stay whatever somebody writes around them, because they keep the readers safe. A
     * release can change them.
     */
    List<String> sentences(Template template) {
      var sentences = new ArrayList<String>();
      for (var number = 1; ; number++) {
        var sentence = lines.getProperty(template + ".keep." + number);
        if (sentence == null) {
          return sentences;
        }
        sentences.add(sentence);
      }
    }
  }

  /**
   * Only for {@link Wordings}, which knows the words that count.
   *
   * @param values exactly the fields of the template, without the secret one
   */
  static Letter of(Template template, Map<Field, String> values, EmailText text) {
    var wanted = EnumSet.noneOf(Field.class);
    wanted.addAll(template.fields());
    if (template.secret() != null) {
      wanted.remove(template.secret());
    }
    if (!wanted.equals(values.keySet())) {
      throw new IllegalArgumentException(template + " needs " + wanted);
    }
    var harmless = new EnumMap<Field, String>(Field.class);
    values.forEach(
        (field, value) -> harmless.put(field, field.isOnlyOurs() ? value : withoutLinks(value)));
    if (template.secret() != null) {
      harmless.put(template.secret(), placeOf(template.secret()));
    }
    return new Letter(template, fill(text.subject(), harmless), fill(text.body(), harmless));
  }

  /**
   * Somebody typed it, and every link in our emails must be one of ours. Mail programs make a link
   * of "word.word" by themselves, also without "http", so a space follows each dot.
   */
  public static String withoutLinks(String value) {
    var whole = value.replaceAll("[{}]", "").replace(ENCODED_START, "= ?");
    var plain = STARS.matcher(whole).replaceAll("*");
    var typed = LINK_START.matcher(plain).replaceAll(" ").codePoints();
    var harmless = new StringBuilder();
    var afterDot = false;
    for (var character : typed.toArray()) {
      if (afterDot && !Character.isSpaceChar(character)) {
        harmless.append(' ');
      }
      harmless.appendCodePoint(character);
      afterDot = isLikeADot(character);
    }
    return harmless.toString();
  }

  /** Every character that stands for a dot, or holds one, such as those of other languages. */
  private static boolean isLikeADot(int character) {
    var plain = Normalizer.normalize(Character.toString(character), Normalizer.Form.NFKC);
    return plain.contains(".") || plain.contains("\u3002");
  }

  static String withSecret(Template template, String body, String secret) {
    return body.replace(placeOf(template.secret()), secret);
  }

  private static String placeOf(Field field) {
    return "{" + field + "}";
  }

  /** "a Practice Admin" or "Staff". */
  public static String role(Role role) {
    return words("ROLE." + role);
  }

  /** Who reset somebody. */
  public static String resetBy(Role role) {
    return words("RESET_BY." + role);
  }

  /** What somebody with this role does to have the own sign-in reset. */
  public static String help(Role role) {
    return words("HELP." + role);
  }

  /** "1 day" or "7 days". */
  public static String days(long number) {
    return number + (number == 1 ? " day" : " days");
  }

  /** "1 hour" or "24 hours". */
  public static String hours(long number) {
    return number + (number == 1 ? " hour" : " hours");
  }

  /** "20 minutes". The range of every such setting begins with more than one. */
  public static String minutes(long number) {
    return number + " minutes";
  }

  /** "28 February 2027, 1:05 pm Australian Eastern Daylight Time". */
  public static String moment(Instant moment, ZoneId zone) {
    return MOMENT.format(moment.atZone(zone));
  }

  /** "28 February 2027". */
  public static String date(LocalDate date) {
    return DATE.format(date);
  }

  private static String words(String name) {
    return OURS.line(name);
  }

  /** These words when a field says nothing. A paragraph that was only this field goes with it. */
  static String without(String words, Field field) {
    var place = placeOf(field);
    return words.replace("\n\n" + place + "\n\n", "\n\n").replace(place, "");
  }

  private static String fill(String words, Map<Field, String> values) {
    var all = words;
    for (var one : values.entrySet()) {
      if (one.getValue().isEmpty()) {
        all = without(all, one.getKey());
      }
    }
    var whole = all;
    // One pass, so that nothing in a value is taken for a field.
    var filled =
        PLACE
            .matcher(whole)
            .replaceAll(place -> {
              var value = values.get(Field.valueOf(place.group(1)));
              if (value == null) {
                throw new IllegalStateException(place.group() + " is not declared");
              }
              var isLast = place.end() == whole.length() || whole.charAt(place.end()) == '\n';
              return Matcher.quoteReplacement(isLast ? value.stripTrailing() : value);
            });
    // A name that ends with one sign, before the other one in the words.
    return filled.replace(ENCODED_START, "= ?");
  }
}
