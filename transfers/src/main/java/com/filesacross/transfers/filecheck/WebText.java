package com.filesacross.transfers.filecheck;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import javax.xml.stream.XMLStreamReader;

/**
 * What an XML can hold of the web. A browser shows such elements as a page wherever they stand, so
 * only what formats text is accepted, as FHIR allows it for the text of a health record: chapters 7
 * to 11 and 15 of HTML 4.0 without what is outdated, links and pictures
 * (https://hl7.org/fhir/R5/narrative.html).
 */
final class WebText {

  private static final String WEB_PAGE = "http://www.w3.org/1999/xhtml";

  /** Drawings and transformations can run scripts, and no record needs them. */
  private static final Set<String> NEVER =
      Set.of("http://www.w3.org/2000/svg", "http://www.w3.org/1999/XSL/Transform");

  private static final Set<String> FORMATTING =
      Set.of(
          "a",
          "abbr",
          "acronym",
          "address",
          "b",
          "bdo",
          "big",
          "blockquote",
          "br",
          "caption",
          "cite",
          "code",
          "col",
          "colgroup",
          "dd",
          "dfn",
          "div",
          "dl",
          "dt",
          "em",
          "h1",
          "h2",
          "h3",
          "h4",
          "h5",
          "h6",
          "hr",
          "i",
          "img",
          "kbd",
          "li",
          "ol",
          "p",
          "pre",
          "q",
          "samp",
          "small",
          "span",
          "strong",
          "sub",
          "sup",
          "table",
          "tbody",
          "td",
          "tfoot",
          "th",
          "thead",
          "tr",
          "tt",
          "ul",
          "var");

  private static final Set<String> SCHEMES = Set.of("http", "https", "mailto");

  /**
   * A picture that stands in the text itself. It is looked into like every other file in an XML.
   */
  private static final Pattern PICTURE =
      Pattern.compile("\\s*+data:image/(?:png|jpeg);base64,[A-Za-z0-9+/=\\s]++");

  /** Browsers leave these out of an address, wherever they stand. */
  private static final Pattern IGNORED = Pattern.compile("[\\x00-\\x20\\x7f-\\xa0]");

  /** Beside the XML, and not in it or anywhere else. Health records name "CDA.xsl". */
  private static final Pattern PLAIN_NAME =
      Pattern.compile("[\\p{L}\\p{N}_][\\p{L}\\p{N}_. -]{0,99}");

  private static final Pattern HREF = Pattern.compile("href\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");

  private WebText() {}

  static void checkElement(XMLStreamReader reader, boolean isOutermost) {
    var space = String.valueOf(reader.getNamespaceURI());
    var name = reader.getLocalName();
    var isPage = space.equals(WEB_PAGE);
    if (NEVER.contains(space)
        || isOutermost && (isPage || name.equalsIgnoreCase("svg") || name.equalsIgnoreCase("html"))
        || isPage && !FORMATTING.contains(name)) {
      throw new RefusedException(Why.WRONG_KIND);
    }
    if (isPage) {
      for (var at = 0; at < reader.getAttributeCount(); at++) {
        checkAttribute(
            name,
            reader.getAttributeLocalName(at).toLowerCase(Locale.ROOT),
            reader.getAttributeValue(at));
      }
    }
  }

  private static void checkAttribute(String element, String name, String value) {
    if (element.equals("img") && name.equals("src") && PICTURE.matcher(value).matches()) {
      return;
    }
    if (name.startsWith("on") || (name.equals("href") || name.equals("src")) && !isSafe(value)) {
      throw new RefusedException(Why.WRONG_KIND);
    }
  }

  private static boolean isSafe(String address) {
    var beginning = address.length() > 2000 ? address.substring(0, 2000) : address;
    var plain = IGNORED.matcher(beginning).replaceAll("");
    var end = plain.indexOf(':');
    if (end < 0) {
      return address.length() == beginning.length();
    }
    var scheme = plain.substring(0, end);
    // After one of these, a colon belongs to the rest of the address.
    return scheme.chars().anyMatch(one -> one == '/' || one == '?' || one == '#')
        || SCHEMES.contains(scheme.toLowerCase(Locale.ROOT));
  }

  /** How it should look can stand in a file beside it, which nobody gets here. */
  static void checkStyle(String said) {
    var href = HREF.matcher(said);
    if (!href.find()) {
      throw new RefusedException(Why.WRONG_KIND);
    }
    var name = href.group(1) == null ? href.group(2) : href.group(1);
    if (!PLAIN_NAME.matcher(name).matches() || href.find()) {
      throw new RefusedException(Why.WRONG_KIND);
    }
  }
}
