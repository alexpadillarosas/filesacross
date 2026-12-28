package com.filesacross.server.visitor;

import com.filesacross.core.log.ErrorSummary;
import com.filesacross.transfers.pdf.SignedFormPrinter;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import org.jboss.logging.Logger;

/**
 * Uses the fonts of the PDFs once when the server starts, so that we hear that they are missing
 * before an Old Practice does. Everything else works without them, so the start neither waits for
 * this nor fails with it. infra/tests/check-release.sh looks for both lines in the log.
 */
@ApplicationScoped
public class FontCheck {

  private static final Logger LOG = Logger.getLogger(FontCheck.class);

  private final SignedFormPrinter printer;

  FontCheck(SignedFormPrinter printer) {
    this.printer = printer;
  }

  void start(@Observes StartupEvent event) {
    Thread.ofPlatform().daemon().name("fonts").start(this::check);
  }

  void check() {
    try {
      printer.prepare();
      LOG.info("The fonts of the PDFs can be used");
    } catch (Exception | Error e) {
      LOG.errorf(
          "The fonts of the PDFs can't be used. Is fontconfig installed? %s", ErrorSummary.of(e));
    }
  }
}
