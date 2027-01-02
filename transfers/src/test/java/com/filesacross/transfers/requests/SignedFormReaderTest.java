package com.filesacross.transfers.requests;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.transfers.requests.FormCopy.Detail;
import com.filesacross.transfers.requests.FormCopy.Drawing;
import com.filesacross.transfers.requests.FormCopy.Heading;
import com.filesacross.transfers.requests.FormCopy.Paragraph;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * The copy for one Old Practice. The files beside this test are stored forms with invented facts.
 * The code of three commits wrote them, and not this one: 5bb6325 and 7f203a2 for the first version
 * of the words, with which only the Patient could sign, and ab5cf6c for the second. There is one
 * for each way to sign. Story 7.3 wrote those of the third, also for Old Practices that somebody
 * typed, which have no state. They never change: when the writer does, the reader must still know
 * them.
 */
class SignedFormReaderTest {

  static final UUID PACK = id("ff");
  static final UUID OWN = id("0a");
  private static final String DRAWN = "2-patient-drawn";

  static Stream<String> forms() {
    return Stream.of(
        "1-patient-drawn",
        "1-patient-typed",
        DRAWN,
        "2-patient-typed",
        "2-helper-drawn",
        "2-helper-typed",
        "2-parent",
        "2-parent-typed",
        "2-guardian",
        "2-guardian-typed",
        "2-attorney",
        "2-attorney-typed",
        "2-other",
        "2-other-drawn",
        // Under 18, which the form says.
        "2-child-parent",
        "2-child-alone",
        "3-patient-drawn",
        "3-patient-typed",
        "3-helper-drawn",
        "3-helper-typed",
        "3-parent",
        "3-parent-typed",
        "3-guardian",
        "3-guardian-typed",
        "3-attorney",
        "3-attorney-typed",
        "3-other",
        "3-other-drawn",
        "3-child-parent",
        "3-child-alone",
        // With Old Practices that somebody typed.
        "3-patient-as-typed",
        "3-helper-as-typed",
        "3-parent-as-typed",
        "3-patient-on-public-page");
  }

  /** Whoever adds a version adds its forms, also those that nobody signs with later. */
  @Test
  void eachVersionOfTheWordsHasStoredForms() {
    for (var version = 1; version <= FormWords.VERSION; version++) {
      var number = version + "";
      var its = forms().filter(name -> name.startsWith(number + "-")).map(name -> form(name));
      assertThat(its)
          .as("Version " + number)
          .allMatch(form -> form.contains("<b>Version of the words</b><br />" + number + "</p>"))
          .anyMatch(form -> form.contains("Drawn on the screen"))
          .anyMatch(form -> form.contains("Name typed"));
    }
    for (var version : List.of("2", "3")) {
      assertThat(form(version + "-child-parent")).contains("is under 18");
      assertThat(form(version + "-child-alone")).contains("is under 18");
    }
    for (var who : List.of("patient", "helper", "parent")) {
      assertThat(form("3-%s-as-typed".formatted(who))).contains("in Dubbo for a copy");
    }
    assertThat(form("3-patient-on-public-page")).contains("practice's public page");
    // Each way to sign that one version has, the next one has too.
    assertThat(forms().filter(name -> name.startsWith("3-")).map(name -> name.substring(2)))
        .containsAll(
            forms().filter(name -> name.startsWith("2-")).map(name -> name.substring(2)).toList());
    // Whoever signs for somebody else signs with their own name.
    assertThat(form("3-parent-as-typed"))
        .contains("<b>Typed name</b><br />Kim Signer</p>")
        .doesNotContain("<b>Typed name</b><br />Zo");
  }

  private static UUID id(String end) {
    return UUID.fromString("0197e000-0000-7000-8000-0000000000" + end);
  }

  static String form(String name) {
    try (var file =
        SignedFormReaderTest.class.getResourceAsStream("signed-form-" + name + ".html")) {
      return new String(file.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static Optional<FormCopy> read(String file) {
    return SignedFormReader.copyFor(file.getBytes(StandardCharsets.UTF_8), PACK, OWN);
  }

  @Test
  void aCopyHasEveryWordAndOnlyTheOwnParagraph() {
    var name = "Zoë <Example> & Söhne";
    var own = "Possum Creek \"Family\" Practice";
    var copy = read(form(DRAWN)).orElseThrow();
    assertThat(copy.signedAt()).isEqualTo(Instant.parse("2026-12-26T03:04:05.678Z"));
    assertThat(copy.lines())
        .containsExactly(
            new Paragraph(
                "Invented Practice One would like to have a copy of the medical records of "
                    + name
                    + ". This form says who will be asked, and what happens then."),
            new Heading("The details"),
            new Detail("Name", name),
            new Detail("Previous name", "Zoë Nguyễn"),
            new Detail("Date of birth", "23 April 1961"),
            new Detail("Phone", "0491 570 006"),
            new Detail("Email", "zoe@patient.example"),
            new Heading("Who will be asked"),
            new Paragraph(
                "Invented Practice One will ask %2$s in Dubbo, NSW, for a copy of the medical records of %1$s, born 23 April 1961. %2$s will learn that %1$s now goes to Invented Practice One, and will see the details on this form, also the contact details. %2$s may charge a fee for the copy. If so, they will contact you about it, and you pay them directly."
                    .formatted(name, own)),
            new Heading("What you should know"),
            new Paragraph(
                "The records are sent through FilesAcross. FilesAcross is a separate company. It receives the records, checks the files for viruses, and checks that the name and date of birth are right. It keeps the records only for a short time, until Invented Practice One has them, and then deletes them."),
            new Paragraph("FilesAcross never asks you for money."),
            new Paragraph(
                "You can change your mind until the records have been sent. Please phone Invented Practice One on (02) 5550 1199."),
            new Heading("Signature"),
            new Detail("Name", name),
            new Detail("Date of birth", "23 April 1961"),
            new Detail("Is this right?", "Yes, this is right"),
            new Paragraph(
                "I agree to what this form says. Invented Practice One may ask for a copy of the medical records of "
                    + name
                    + ", and whoever is asked may give it to Invented Practice One through FilesAcross."),
            new Drawing(
                new DrawnSignature(
                    List.of(List.of(100, 200, 400, 100, 700, 300), List.of(800, 50)))),
            new Detail("How it was signed", "Drawn on the screen"),
            new Detail("Device", "The tablet of the practice"),
            new Detail("Time", "26 December 2026, 2:04:05 PM (Australia/Sydney, UTC+11:00)"),
            new Detail("The same time in UTC", "2026-12-26T03:04:05.678Z"),
            new Detail("Version of the words", "2"));
  }

  /** An independent look at the same file, by the XML reader of Java. */
  @ParameterizedTest
  @MethodSource("forms")
  void nothingButTheOthersAndTheNumberIsLeftOut(String name) throws Exception {
    var factory = DocumentBuilderFactory.newInstance();
    factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
    var page =
        factory
            .newDocumentBuilder()
            .parse(new ByteArrayInputStream(form(name).getBytes(StandardCharsets.UTF_8)));
    var texts = new ArrayList<String>();
    addTexts((Element) page.getElementsByTagName("main").item(0), texts);
    // The title, which belongs to the file, and the number with its name.
    texts.removeFirst();
    texts.removeLast();
    texts.removeLast();
    var copy = read(form(name)).orElseThrow();
    assertThat(copy.lines().stream().flatMap(SignedFormReaderTest::textsOf)).isEqualTo(texts);
    assertThat(copy.toString())
        .doesNotContain("Riverside", "Wattle", "Parkes", "Orange", "0197e000");
  }

  private static void addTexts(Element element, List<String> texts) {
    var other = element.getAttribute("data-old-practice");
    if (!other.isEmpty() && !other.equals(OWN.toString())) {
      return;
    }
    for (var child = element.getFirstChild(); child != null; child = child.getNextSibling()) {
      if (child instanceof Element inside) {
        addTexts(inside, texts);
      } else if (child.getNodeType() == Node.TEXT_NODE && !child.getTextContent().isBlank()) {
        texts.add(child.getTextContent());
      }
    }
    if (element.getTagName().equals("path")) {
      texts.add(element.getAttribute("d"));
    }
  }

  private static Stream<String> textsOf(FormCopy.Line line) {
    return switch (line) {
      case Heading(var text) -> Stream.of(text);
      case Paragraph(var text) -> Stream.of(text);
      case Detail(var label, var value) -> Stream.of(label, value);
      case Drawing(var signature) -> Stream.of(signature.path());
    };
  }

  @Test
  void theCopyOfEachPracticeHasItsOwnParagraph() {
    var file = form(DRAWN).getBytes(StandardCharsets.UTF_8);
    for (var one : List.of("Riverside b", "Possum a", "Wattle c")) {
      var name = one.split(" ")[0];
      var copy = SignedFormReader.copyFor(file, PACK, id("0" + one.split(" ")[1])).orElseThrow();
      assertThat(copy.toString()).contains(name);
      for (var other : List.of("Riverside", "Possum", "Wattle")) {
        if (!other.equals(name)) {
          assertThat(copy.toString()).doesNotContain(other);
        }
      }
    }
  }

  /** From and to: each is a change that somebody or something could have made. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "<!DOCTYPE html>|<!DOCTYPE html >",
        "<main>|<main><script>x</script>",
        "width:100%|width:99%",
        "<p>FilesAcross|<p class=\"a\">FilesAcross",
        "<p>FilesAcross never|<p>FilesAcross <b>never</b>",
        "<p>FilesAcross never|<p>Files&#65;cross never",
        "<p>FilesAcross never|<p>Files&nbsp;Across never",
        "<p>FilesAcross never|<p>Files & Across never",
        "<p>FilesAcross never|<!-- Riverside --><p>FilesAcross never",
        "<p>FilesAcross never|\n<p>FilesAcross never",
        "<p>FilesAcross never|<ul><li>FilesAcross never",
        "0000000000b\">|0000000000B\">",
        "0000000000b\">|0000000000a\">",
        "0000000000a\">|0000000000d\">",
        "0000000000b\">|0000000000b\" title=\"x\">",
        "0000000000b\">|1-1-1-1-1\">",
        "M800 50l0 0|M800 50",
        "M800 50l0 0|M800 050l0 0",
        "M800 50l0 0|M800 50l0 0M",
        "M800 50l0 0|M1001 50l0 0",
        "M800 50l0 0|M800 50Z",
        "M100 200L400 100L700 300M800 50l0 0|M800 50l0 0",
        "M100 200L400 100L700 300M800 50l0 0|",
        "Drawn on the screen|Name typed",
        "<b>Device</b>|<b>Device </b>",
        "<b>Name</b><br />|<b>Name of the patient</b><br />",
        "05.678Z|05.6780Z",
        "05.678Z|05",
        "</b><br />2</p>|</b><br />4</p>",
        "</b><br />2</p>|</b><br />02</p>",
        "</b><br />2</p>|</b><br />0</p>",
        "0000000000ff|0000000000fe",
        "</html>\n|</html>",
        "</html>\n|</html>\n\n",
      })
  void withAnythingUnexpectedThereIsNoCopy(String change) {
    var form = form(DRAWN);
    var from = change.substring(0, change.indexOf('|'));
    assertThat(form).contains(from);
    assertThat(read(form.replace(from, change.substring(change.indexOf('|') + 1)))).isEmpty();
  }

  @Test
  void aFileThatIsCutOffOrIsNoTextGivesNoCopy() {
    var file = form(DRAWN).getBytes(StandardCharsets.UTF_8);
    for (var length = 0; length < file.length; length += 7) {
      assertThat(SignedFormReader.copyFor(Arrays.copyOf(file, length), PACK, OWN)).isEmpty();
    }
    var broken = file.clone();
    broken[form(DRAWN).indexOf("Zo") + 2] = (byte) 0xff;
    assertThat(SignedFormReader.copyFor(broken, PACK, OWN)).isEmpty();
    assertThat(SignedFormReader.copyFor(file, PACK, id("0d"))).isEmpty();
    assertThat(SignedFormReader.copyFor(file, OWN, OWN)).isEmpty();
  }
}
