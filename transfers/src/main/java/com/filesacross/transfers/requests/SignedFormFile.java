package com.filesacross.transfers.requests;

import com.filesacross.core.gate.SigningDevice;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * The Signed Form as one file. It is a web page that holds everything itself, because that needs no
 * library here and no program of ours to be read, now or in many years, and because it can hold a
 * name in any alphabet. It has no scripts, loads nothing, and forbids both. Everything that
 * somebody typed is escaped, and a drawn signature is only numbers.
 *
 * <p>Each paragraph about an Old Practice stands alone and says which entry of the Directory it is,
 * so that a copy for that one can be made without a hint at the others.
 *
 * <p><b>Nothing here changes what is stored already.</b> {@link SignedFormReader} takes only what
 * it knows exactly. So whoever changes any fixed part below, also a space, the style or the order,
 * must keep the old part for the reader, which must then know both. Otherwise no Old Practice sees
 * a form any more that was signed before. The files beside SignedFormReaderTest show that: they
 * stay as they are, and one of the new kind joins them.
 */
final class SignedFormFile {

  private static final DateTimeFormatter LOCAL =
      DateTimeFormatter.ofPattern("d MMMM uuuu, h:mm:ss a", Locale.ENGLISH);

  private static final String STYLE =
      "body{font:1rem/1.5 sans-serif;max-width:45rem;margin:2rem auto;padding:0 1rem}"
          + "p,dd{overflow-wrap:anywhere}dt{font-weight:bold}dd{margin:0 0 .5rem}"
          + "svg{display:block;width:100%;border:1px solid}"
          + "path{fill:none;stroke:currentColor;stroke-width:6;stroke-linecap:round;"
          + "stroke-linejoin:round}";

  /**
   * Everything before the first word, with the style above. A file with another beginning isn't one
   * of these: see above before you change it.
   */
  static final String START =
      """
      <!DOCTYPE html>
      <html lang="en-AU" xmlns="http://www.w3.org/1999/xhtml">
      <head>
      <meta charset="utf-8" />
      <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'" />
      <meta name="viewport" content="width=device-width" />
      <title>Signed form</title>
      <style>\
      """
          + STYLE
          + "</style>\n</head>\n<body>\n<main>\n<h1>Signed form</h1>\n<div id=\"text\">\n";

  // These, too, are in every stored form: see above.
  static final String OLD_PRACTICE = "<p data-old-practice=\"";
  static final String SIGNATURE = "</div>\n<section id=\"signature\">\n<h2>";
  static final String DRAWING =
      "<svg viewBox=\"0 0 %d %d\" role=\"img\" aria-label=\"The drawn signature\""
              .formatted(DrawnSignature.WIDTH, DrawnSignature.HEIGHT)
          + " xmlns=\"http://www.w3.org/2000/svg\"><path d=\"";
  static final String AFTER_DRAWING = "\" /></svg>\n";
  static final String END = "</section>\n</main>\n</body>\n</html>\n";

  // What stands beside the signature. The reader looks for exactly these: see above.
  static final String HEADING = "Signature";
  static final String SIGNED_BY = "Signed by";
  static final String SIGNED_FOR = "Signed for";
  static final String BORN_OF = "Date of birth of ";
  static final String NAME = "Name";
  static final String BORN = "Date of birth";
  static final String HOW = "How it was signed";
  static final String DRAWN = "Drawn on the screen";
  static final String TYPED = "Name typed";
  static final String TYPED_NAME = "Typed name";
  static final String TICKED = "Ticked";
  static final String DEVICE = "Device";
  static final String TIME = "Time";
  static final String UTC = "The same time in UTC";
  static final String VERSION = "Version of the words";

  /** The ID of the SigningPack, which is the same for every Old Practice. */
  static final String NUMBER = "Number of this form";

  private final StringBuilder page = new StringBuilder();

  private SignedFormFile() {}

  /**
   * @param who signed it, as the text says it too
   * @param device that the code was shown for, or the public page
   * @param at the moment of the signature
   * @param zone of the practice
   */
  static byte[] of(
      FormText text,
      WhoSigns who,
      GivenSignature signature,
      SigningDevice device,
      UUID pack,
      Instant at,
      ZoneId zone) {
    var file = new SignedFormFile();
    file.write(text, who, signature, device, pack, at, zone);
    return file.page.toString().getBytes(StandardCharsets.UTF_8);
  }

  private void write(
      FormText text,
      WhoSigns who,
      GivenSignature signature,
      SigningDevice device,
      UUID pack,
      Instant at,
      ZoneId zone) {
    page.append(START);
    element("p", text.intro());
    element("h2", text.detailsHeading());
    list(text.details());
    if (text.who() != null) {
      element("h2", text.who().heading());
      list(text.who().details());
      element("p", text.who().text());
    }
    element("h2", text.agreeHeading());
    for (var one : text.oldPractices()) {
      page.append(OLD_PRACTICE).append(one.entry()).append("\">");
      page.append(escaped(one.text())).append("</p>\n");
    }
    element("h2", text.knowHeading());
    text.know().forEach(paragraph -> element("p", paragraph));
    page.append(SIGNATURE).append(HEADING).append("</h2>\n");
    if (who instanceof WhoSigns.SomeoneElse signer) {
      fact(SIGNED_BY, signer.name());
      fact(SIGNED_FOR, text.name());
      fact(BORN_OF + text.name(), text.born());
    } else {
      fact(NAME, text.name());
      fact(BORN, text.born());
    }
    fact(text.question(), text.yes());
    element("p", text.agreement());
    if (signature.method() == SigningMethod.DRAWN) {
      page.append(DRAWING).append(signature.drawing().path()).append(AFTER_DRAWING);
      fact(HOW, DRAWN);
    } else {
      fact(TYPED_NAME, signature.typedName());
      fact(TICKED, text.ownSignature());
      fact(HOW, TYPED);
    }
    fact(
        DEVICE,
        switch (device) {
          case TABLET -> "The tablet of the practice";
          case PHONE ->
              switch (who.kind()) {
                case PATIENT -> "The patient's own phone";
                // Nobody checked whose it was.
                case PATIENT_WITH_HELP, SOMEONE_ELSE ->
                    "A phone, and not the tablet of the practice";
              };
          // Nobody knows more.
          case EMAIL -> "From a link that was emailed";
          case PUBLIC_PAGE ->
              "Signed on the practice's public page. The email address of the person who signed was"
                  + " confirmed with a code.";
        });
    var local = at.atZone(zone);
    fact(
        TIME,
        "%s (%s, UTC%s)"
            .formatted(
                LOCAL.format(local),
                zone.getId(),
                local.getOffset().equals(ZoneOffset.UTC) ? "" : local.getOffset()));
    fact(UTC, at.toString());
    fact(VERSION, Integer.toString(text.words()));
    fact(NUMBER, pack.toString());
    page.append(END);
  }

  private void list(List<FormText.Detail> details) {
    page.append("<dl>\n");
    for (var detail : details) {
      element("dt", detail.label());
      element("dd", detail.value());
    }
    page.append("</dl>\n");
  }

  private void fact(String label, String value) {
    page.append("<p><b>").append(escaped(label)).append("</b><br />");
    page.append(escaped(value)).append("</p>\n");
  }

  private void element(String name, String content) {
    page.append('<').append(name).append('>').append(escaped(content));
    page.append("</").append(name).append(">\n");
  }

  /** For the content of an element. No text ever gets into an attribute. */
  private static String escaped(String text) {
    return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
  }
}
