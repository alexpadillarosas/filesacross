package com.filesacross.transfers.requests;

import com.filesacross.transfers.requests.FormText.Detail;
import com.filesacross.transfers.requests.FormText.Paragraph;
import jakarta.enterprise.context.ApplicationScoped;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The only place that has the words of the form, and puts the facts in them. It needs nothing but
 * those, so that a form can be shown before anything is stored.
 */
@ApplicationScoped
public class FormWords {

  /** The newest one, which everybody signs who signs now. */
  public static final int VERSION = 1;

  private static final Pattern PLACE = Pattern.compile("\\{([a-zA-Z]+)}");
  private static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("d MMMM uuuu", Locale.ENGLISH);

  private final int version;
  private final Properties words;

  public FormWords() {
    this(VERSION, read(VERSION));
  }

  /** For tests, and nobody else: other words, as a later release may have them. */
  public FormWords(int version, Properties words) {
    this.version = version;
    this.words = words;
  }

  public FormText with(FormFacts facts) {
    var patient = facts.patient();
    var born = DATE.format(patient.dateOfBirth());
    var values =
        Map.of(
            "name",
            patient.name(),
            "born",
            born,
            "practice",
            facts.practice(),
            "practicePhone",
            grouped(facts.phone()));
    var details = new ArrayList<Detail>();
    add(details, "name", patient.name());
    add(details, "previousName", patient.previousName());
    add(details, "dateOfBirth", born);
    add(details, "phone", patient.phone() == null ? null : grouped(patient.phone()));
    add(details, "email", patient.email());
    return new FormText(
        version,
        patient.name(),
        born,
        fill("intro", values),
        fill("detailsHeading", values),
        List.copyOf(details),
        patient.someoneElseSigns() ? fill("someoneElse", values) : null,
        fill("agreeHeading", values),
        facts.oldPractices().stream()
            .map(one -> {
              var all = new HashMap<>(values);
              all.put("oldPractice", one.name());
              all.put("suburb", one.suburb());
              all.put("state", one.state().name());
              return new Paragraph(one.id(), fill("oldPractice", all));
            })
            .toList(),
        fill("knowHeading", values),
        List.of(
            fill("filesAcross", values),
            fill("money", values),
            fill("child", values),
            fill("withdraw", values)),
        fill("question", values),
        fill("yes", values),
        fill("agreement", values),
        fill("ownSignature", values));
  }

  private void add(List<Detail> details, String label, String value) {
    if (value != null) {
      details.add(new Detail(fill(label, Map.of()), value));
    }
  }

  /** In one pass, so that nothing in a name is taken for a place. */
  private String fill(String word, Map<String, String> values) {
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

  /** As an Australian number is usually written, such as (02) 5550 1234 or 0491 570 006. */
  static String grouped(String digits) {
    return digits
        .replaceFirst("^(0[2378])(\\d{4})(\\d{4})$", "($1) $2 $3")
        .replaceFirst("^(0[45]\\d\\d|1[38]00)(\\d{3})(\\d{3})$", "$1 $2 $3")
        .replaceFirst("^(13)(\\d\\d)(\\d\\d)$", "$1 $2 $3");
  }

  private static Properties read(int version) {
    var words = new Properties();
    try (var file =
        new InputStreamReader(
            FormWords.class.getResourceAsStream("form-words-" + version + ".properties"),
            StandardCharsets.UTF_8)) {
      words.load(file);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    return words;
  }
}
