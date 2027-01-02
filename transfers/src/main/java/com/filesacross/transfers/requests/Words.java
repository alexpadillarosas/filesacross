package com.filesacross.transfers.requests;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** One file with the words of a form, and how facts get into them. */
final class Words {

  private static final Pattern PLACE = Pattern.compile("\\{([a-zA-Z]+)}");

  private final Properties words;

  Words(Properties words) {
    this.words = words;
  }

  /**
   * @param file beside this class, without its ending
   */
  static Words read(String file) {
    var words = new Properties();
    try (var content =
        new InputStreamReader(
            Words.class.getResourceAsStream(file + ".properties"), StandardCharsets.UTF_8)) {
      words.load(content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return new Words(words);
  }

  /** In one pass, so that nothing in a name is taken for a place. */
  String fill(String word, Map<String, String> values) {
    var text = words.getProperty(word);
    if (text == null) {
      throw new IllegalStateException("The form has no words for " + word);
    }
    return PLACE
        .matcher(text)
        .replaceAll(place -> {
          var value = values.get(place.group(1));
          if (value == null) {
            throw new IllegalStateException("Nothing belongs into " + place.group());
          }
          return Matcher.quoteReplacement(value);
        });
  }
}
