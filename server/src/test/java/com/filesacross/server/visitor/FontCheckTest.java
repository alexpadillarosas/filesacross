package com.filesacross.server.visitor;

import static org.assertj.core.api.Assertions.assertThat;

import com.filesacross.transfers.pdf.SignedFormPrinter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Where the server has no fonts, the log says so. PackagedServerIT looks at the real start. */
class FontCheckTest {

  private final List<LogRecord> log = new ArrayList<>();
  private final Handler recorder =
      new Handler() {
        @Override
        public void publish(LogRecord line) {
          log.add(line);
        }

        @Override
        public void flush() {}

        @Override
        public void close() {}
      };

  @BeforeEach
  void listen() {
    Logger.getLogger(FontCheck.class.getName()).addHandler(recorder);
  }

  @AfterEach
  void listenNoMore() {
    Logger.getLogger(FontCheck.class.getName()).removeHandler(recorder);
  }

  @Test
  void itUsesEveryFontAndSaysThatTheyAreThere() {
    new FontCheck(new SignedFormPrinter()).check();
    assertThat(log).extracting(LogRecord::getLevel).containsExactly(Level.INFO);
  }

  /** As Java does it without fontconfig: an Error, of which the cause is only said once. */
  @Test
  void anErrorOfJavaIsAnErrorInTheLogAndNothingElse() {
    new FontCheck(
            new SignedFormPrinter() {
              @Override
              public void prepare() {
                throw new ExceptionInInitializerError(new IllegalStateException("A detail"));
              }
            })
        .check();
    assertThat(log).hasSize(1);
    assertThat(log.getFirst().getLevel().getName()).isIn("ERROR", "SEVERE");
    assertThat(log.getFirst().getMessage() + Arrays.toString(log.getFirst().getParameters()))
        .contains("fontconfig")
        .doesNotContain("A detail");
  }
}
