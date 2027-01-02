package com.filesacross.transfers.requests;

import com.filesacross.core.practices.PhoneNumber;
import com.filesacross.transfers.requests.FormText.Detail;
import com.filesacross.transfers.requests.FormText.Paragraph;
import com.filesacross.transfers.requests.FormText.WhoPart;
import com.filesacross.transfers.requests.WhoSigns.Patient;
import com.filesacross.transfers.requests.WhoSigns.SomeoneElse;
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
  public static final int VERSION = 3;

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
    var who = facts.who();
    var born = DATE.format(patient.dateOfBirth());
    var values = new HashMap<String, String>();
    values.put("name", patient.name());
    values.put("born", born);
    values.put("practice", facts.practice());
    values.put("practicePhone", grouped(facts.phone()));
    var details = new ArrayList<Detail>();
    add(details, "name", patient.name());
    add(details, "previousName", patient.previousName());
    add(details, "dateOfBirth", born);
    add(details, "phone", patient.phone() == null ? null : grouped(patient.phone()));
    add(details, "email", patient.email());
    var isSomeoneElse = who.kind() == SignedBy.SOMEONE_ELSE;
    var part = part(who, values);
    var know = new ArrayList<String>();
    if (facts.isUnder18()) {
      know.add(fill("child", values));
    }
    if (isSomeoneElse) {
      know.add(fill("messages", values));
    }
    for (var word : List.of("filesAcross", "money", "withdraw")) {
      know.add(fill(word, values));
    }
    return new FormText(
        version,
        patient.name(),
        born,
        fill("intro", values),
        fill(isSomeoneElse ? "detailsHeading.someoneElse" : "detailsHeading", values),
        List.copyOf(details),
        part,
        fill("agreeHeading", values),
        facts.oldPractices().stream()
            .map(one -> {
              var all = new HashMap<>(values);
              all.put("oldPractice", one.name());
              all.put("suburb", one.suburb());
              if (one.state() == null) {
                return new Paragraph(one.id(), fill("oldPracticeAsTyped." + who.kind(), all));
              }
              all.put("state", one.state().name());
              return new Paragraph(one.id(), fill("oldPractice." + who.kind(), all));
            })
            .toList(),
        fill("knowHeading", values),
        List.copyOf(know),
        fill("question", values),
        fill("yes", values),
        fill(
            "agreement."
                + (who instanceof SomeoneElse one ? one.authority().name() : SignedBy.PATIENT),
            values),
        fill("ownSignature", values));
  }

  /**
   * @param values gets those that only this case has
   */
  private WhoPart part(WhoSigns who, Map<String, String> values) {
    var details = new ArrayList<Detail>();
    return switch (who) {
      case Patient(var helper) when helper == null -> null;
      case Patient(var helper) -> {
        values.put("helper", helper);
        add(details, "helper", helper);
        yield new WhoPart(fill("helperHeading", values), details, fill("helperText", values));
      }
      case SomeoneElse(var name, var email, var phone, var authority, var words) -> {
        values.put("signer", name);
        add(details, "name", name);
        // Only here, on a line that says whose words they are. In no sentence of ours.
        var own = words == null ? Map.<String, String>of() : Map.of("words", words);
        add(details, "signsAs", fill("signsAs." + authority, own));
        add(details, "phone", phone == null ? null : grouped(phone));
        add(details, "email", email);
        yield new WhoPart(
            fill("signerHeading", values), details, fill("signerText." + authority, values));
      }
    };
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
    return PhoneNumber.grouped(digits);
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
