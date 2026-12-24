package com.filesacross.core.details;

import com.filesacross.core.names.Pasted;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * The colour that a practice chose, such as "#5b3cc4". It is stored as it was chosen. Text and
 * buttons never use it directly: ui-tokens makes shades of it that can be read, whatever it is.
 */
public record Colour(String value) {

  /** The same as in the database. So nothing else can get into a page or an email. */
  private static final Pattern SHAPE = Pattern.compile("#[0-9a-f]{6}");

  public Colour {
    if (!SHAPE.matcher(value).matches()) {
      throw new IllegalArgumentException("Not a colour");
    }
  }

  /** With or without "#". Nothing when it isn't one. */
  public static Optional<Colour> of(String typed) {
    var plain = Pasted.compact(typed).toLowerCase(Locale.ROOT);
    var value = plain.startsWith("#") ? plain : "#" + plain;
    return SHAPE.matcher(value).matches() ? Optional.of(new Colour(value)) : Optional.empty();
  }
}
