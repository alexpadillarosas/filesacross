package com.filesacross.transfers.filecheck;

import com.filesacross.transfers.filecheck.Examination.Depth;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Locale;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * Looks into an XML: whether it can be read, and at every file that is in it as text. It never
 * opens anything outside itself, and one that defines words of its own is refused, because those
 * can grow without an end or bring something from outside.
 */
final class XmlLook {

  /** Things in things. Real exports have about twenty. */
  private static final int DEEPEST = 200;

  /** A document can stand in it as one long text, and is never in the memory as a whole. */
  private static final int LONGEST_PIECE = 1 << 16;

  /** How Java begins to say that one of its own limits was reached. */
  private static final String LIMIT_REACHED = "JAXP0001000";

  private final Examination examination;
  private final Unpacking unpacking;
  private final Comparison comparison;

  /**
   * @param comparison null when nothing is compared
   */
  XmlLook(Examination examination, Unpacking unpacking, Comparison comparison) {
    this.examination = examination;
    this.unpacking = unpacking;
    this.comparison = comparison;
  }

  void look(Path file, Depth depth) {
    // Its errors of the disk are none of the file, and the reader for XML would mix them up.
    try (var in = Reading.of(file)) {
      var reader = factory().createXMLStreamReader(in.part(in.size()));
      try {
        read(reader, depth);
      } finally {
        reader.close();
      }
    } catch (XMLStreamException e) {
      // Its text can quote the file, so it goes nowhere.
      var text = String.valueOf(e.getMessage());
      throw new RefusedException(text.contains(LIMIT_REACHED) ? Why.TOO_MUCH : Why.DAMAGED);
    } catch (OutOfMemoryError _) {
      // Java keeps a whole attribute or comment in the memory. It would be the same each time.
      throw new RefusedException(Why.TOO_MUCH);
    }
  }

  private static XMLInputFactory factory() {
    var factory = XMLInputFactory.newDefaultFactory();
    factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
    factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
    factory.setProperty(XMLInputFactory.IS_COALESCING, false);
    // A little more than ours, which is measured below and so doesn't change with Java.
    factory.setProperty("jdk.xml.maxElementDepth", String.valueOf(DEEPEST + 10));
    factory.setProperty("jdk.xml.cdataChunkSize", LONGEST_PIECE);
    factory.setXMLResolver((_, _, _, _) -> {
      throw new XMLStreamException("Nothing outside is opened");
    });
    return factory;
  }

  private void read(XMLStreamReader reader, Depth depth) throws XMLStreamException {
    // What each element around this place says about its own text. That goes on after an inner one.
    var around = new ArrayDeque<Said>();
    var text = new TextFile(examination, unpacking, depth);
    var form = new FormReader(comparison);
    try (text) {
      while (reader.hasNext()) {
        switch (reader.next()) {
          case XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE ->
              throw new RefusedException(Why.NOT_SCANNABLE);
          case XMLStreamConstants.PROCESSING_INSTRUCTION -> {
            if (reader.getPITarget().equals("mso-application")) {
              throw new RefusedException(Why.WRONG_KIND);
            }
            if (reader.getPITarget().equals("xml-stylesheet")) {
              WebText.checkStyle(String.valueOf(reader.getPIData()));
            }
          }
          case XMLStreamConstants.START_ELEMENT -> {
            if (around.size() >= DEEPEST) {
              throw new RefusedException(Why.TOO_MUCH);
            }
            WebText.checkElement(reader, around.isEmpty());
            text.end();
            lookAtAttributes(reader, text);
            var said = new Said(saysItIsAFile(reader), nameOf(reader));
            around.push(said);
            text.begin(said.isFile(), said.name());
            form.begin(reader);
          }
          case XMLStreamConstants.END_ELEMENT -> {
            text.end();
            around.pop();
            form.end();
            if (!around.isEmpty()) {
              text.begin(around.peek().isFile(), around.peek().name());
            }
          }
          case XMLStreamConstants.CHARACTERS,
              XMLStreamConstants.CDATA,
              XMLStreamConstants.SPACE -> {
            var signs = reader.getTextCharacters();
            text.add(signs, reader.getTextStart(), reader.getTextLength());
            form.add(signs, reader.getTextStart(), reader.getTextLength());
          }
          default -> {
            // Comments and the ends of the document say nothing.
          }
        }
      }
      form.finish();
    }
  }

  private record Said(boolean isFile, String name) {}

  /** As health records and many other exports say it. */
  private static boolean saysItIsAFile(XMLStreamReader reader) {
    for (var at = 0; at < reader.getAttributeCount(); at++) {
      var name = reader.getAttributeLocalName(at).toLowerCase(Locale.ROOT);
      var value = reader.getAttributeValue(at);
      if (name.equals("representation") && value.equalsIgnoreCase("B64")
          || name.equals("encoding") && value.equalsIgnoreCase("base64")) {
        return true;
      }
    }
    return false;
  }

  private static String nameOf(XMLStreamReader reader) {
    for (var at = 0; at < reader.getAttributeCount(); at++) {
      if (reader.getAttributeLocalName(at).equalsIgnoreCase("fileName")
          && !reader.getAttributeValue(at).isBlank()) {
        return reader.getAttributeValue(at).strip().replace('\\', '/');
      }
    }
    return null;
  }

  private static void lookAtAttributes(XMLStreamReader reader, TextFile text) {
    for (var at = 0; at < reader.getAttributeCount(); at++) {
      var value = reader.getAttributeValue(at).toCharArray();
      text.begin(false, null);
      text.add(value, 0, value.length);
      text.end();
    }
  }
}
