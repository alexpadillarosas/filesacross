package com.filesacross.server.architecture;

import static org.assertj.core.api.Assertions.assertThat;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Q-21, Q-11, AD-3 and NFR-11. The {@code broken} package proves that each rule can really fail.
 */
class ArchitectureTest {

  private static final String REAL = "com.filesacross";
  private static final String BROKEN = "com.filesacross.server.architecture.broken";

  private static final Pattern MEDICAL =
      Pattern.compile(
          "patient|medic|clinic|doctor|hospital|diagnos|gp\\b", Pattern.CASE_INSENSITIVE);

  static List<ArchRule> rules() {
    return ArchitectureRules.all(REAL);
  }

  @ParameterizedTest
  @MethodSource("rules")
  void theCodeFollowsTheDiagram(ArchRule rule) {
    var code =
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages(REAL);
    assertThat(code).isNotEmpty();
    rule.check(code);
  }

  @Test
  void eachRuleCanFail() {
    assertViolations(ArchitectureRules.coreKnowsOnlyItself(BROKEN), 2);
    assertViolations(ArchitectureRules.transfersKnowsOnlyCore(BROKEN), 1);
    assertViolations(ArchitectureRules.amazonOnlyInAdapters(BROKEN), 1);
    assertViolations(ArchitectureRules.oneClock(BROKEN), 8);
    assertViolations(ArchitectureRules.oneWayToTheDatabase(BROKEN), 7);
    assertViolations(ArchitectureRules.oneWayFromTheWeb(BROKEN), 2);
    assertViolations(ArchitectureRules.noOtherKindOfEndpoint(BROKEN), 4);
    assertViolations(ArchitectureRules.oneWayToSendEmail(BROKEN), 2);
    assertViolations(ArchitectureRules.oneWayToFiles(BROKEN), 6);
    assertViolations(ArchitectureRules.nobodyElseUsesTheStandInForScans(BROKEN), 1);
    assertViolations(ArchitectureRules.oneWayToUploads(BROKEN), 2);
    assertViolations(ArchitectureRules.oneWriterOfRequests(BROKEN), 11);
    assertViolations(ArchitectureRules.onlyTheDeletionForgets(BROKEN), 3);
    assertViolations(ArchitectureRules.onlyTheCommandDeletes(BROKEN), 1);
    assertViolations(ArchitectureRules.theCheckOfFilesKnowsNothingElse(BROKEN), 2);
    assertViolations(ArchitectureRules.nothingElseReadsUncheckedFiles(BROKEN), 1);
  }

  private static void assertViolations(ArchRule rule, int lines) {
    JavaClasses broken = new ClassFileImporter().importPackages(BROKEN);
    var details = rule.evaluate(broken).getFailureReport().getDetails();
    assertThat(details.stream().map(detail -> detail.replaceAll(".*\\((.*:\\d+)\\).*", "$1")))
        .as(String.join("\n", details))
        .hasSize(lines);
  }

  @Test
  void coreHoldsNoMedicalWord() throws IOException {
    try (var files = Files.walk(Path.of("../core/src/main"))) {
      for (var file : files.filter(Files::isRegularFile).toList()) {
        assertThat(MEDICAL.matcher(Files.readString(file)).find()).as(file.toString()).isFalse();
      }
    }
    assertThat(MEDICAL.matcher("findPatient").find()).isTrue();
  }
}
