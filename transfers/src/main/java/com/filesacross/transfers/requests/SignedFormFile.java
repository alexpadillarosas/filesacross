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

  private final StringBuilder page = new StringBuilder();

  private SignedFormFile() {}

  /**
   * @param who signed it, as the text says it too
   * @param device that the code was shown for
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
    page.append(
            """
            <!DOCTYPE html>
            <html lang="en-AU" xmlns="http://www.w3.org/1999/xhtml">
            <head>
            <meta charset="utf-8" />
            <meta http-equiv="Content-Security-Policy" content="default-src 'none'; style-src 'unsafe-inline'" />
            <meta name="viewport" content="width=device-width" />
            <title>Signed form</title>
            <style>\
            """)
        .append(STYLE)
        .append("</style>\n</head>\n<body>\n<main>\n<h1>Signed form</h1>\n<div id=\"text\">\n");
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
      page.append("<p data-old-practice=\"").append(one.entry()).append("\">");
      page.append(escaped(one.text())).append("</p>\n");
    }
    element("h2", text.knowHeading());
    text.know().forEach(paragraph -> element("p", paragraph));
    page.append("</div>\n<section id=\"signature\">\n<h2>Signature</h2>\n");
    if (who instanceof WhoSigns.SomeoneElse signer) {
      fact("Signed by", signer.name());
      fact("Signed for", text.name());
      fact("Date of birth of " + text.name(), text.born());
    } else {
      fact("Name", text.name());
      fact("Date of birth", text.born());
    }
    fact(text.question(), text.yes());
    element("p", text.agreement());
    if (signature.method() == SigningMethod.DRAWN) {
      page.append(
              "<svg viewBox=\"0 0 %d %d\" role=\"img\" aria-label=\"The drawn signature\""
                  .formatted(DrawnSignature.WIDTH, DrawnSignature.HEIGHT))
          .append(" xmlns=\"http://www.w3.org/2000/svg\"><path d=\"")
          .append(signature.drawing().path())
          .append("\" /></svg>\n");
      fact("How it was signed", "Drawn on the screen");
    } else {
      fact("Typed name", signature.typedName());
      fact("Ticked", text.ownSignature());
      fact("How it was signed", "Name typed");
    }
    fact(
        "Device",
        switch (device) {
          case TABLET -> "The tablet of the practice";
          case PHONE ->
              switch (who.kind()) {
                case PATIENT -> "The patient's own phone";
                // Nobody checked whose it was.
                case PATIENT_WITH_HELP, SOMEONE_ELSE ->
                    "A phone, and not the tablet of the practice";
              };
        });
    var local = at.atZone(zone);
    fact(
        "Time",
        "%s (%s, UTC%s)"
            .formatted(
                LOCAL.format(local),
                zone.getId(),
                local.getOffset().equals(ZoneOffset.UTC) ? "" : local.getOffset()));
    fact("The same time in UTC", at.toString());
    fact("Version of the words", Integer.toString(text.words()));
    fact("Number of this form", pack.toString());
    page.append("</section>\n</main>\n</body>\n</html>\n");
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
