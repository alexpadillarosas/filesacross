package com.filesacross.server.architecture;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackages;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.filesacross.core.email.EmailSender;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.lang.ArchRule;
import java.sql.Driver;
import java.sql.DriverManager;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import javax.sql.CommonDataSource;

/**
 * The AD-1 diagram, the one clock, and the one way to the database, from the web and for emails,
 * for code under any root package.
 */
final class ArchitectureRules {

  private static final Set<String> SYSTEM_CLOCK_TYPES =
      Set.of("java.time.Clock", "java.time.InstantSource");
  private static final Set<String> SYSTEM_CLOCKS =
      Set.of(
          "system", "systemUTC", "systemDefaultZone", "tickMillis", "tickSeconds", "tickMinutes");

  private ArchitectureRules() {}

  static List<ArchRule> all(String root) {
    return List.of(
        coreKnowsOnlyItself(root),
        transfersKnowsOnlyCore(root),
        amazonOnlyInAdapters(root),
        oneClock(root),
        oneWayToTheDatabase(root),
        oneWayFromTheWeb(root),
        noOtherKindOfEndpoint(root),
        oneWayToSendEmail(root));
  }

  static ArchRule coreKnowsOnlyItself(String root) {
    return noClasses()
        .that()
        .resideInAPackage(root + ".core..")
        .should()
        .dependOnClassesThat(
            resideInAPackage(root + "..").and(resideOutsideOfPackages(root + ".core..")))
        .allowEmptyShould(true);
  }

  static ArchRule transfersKnowsOnlyCore(String root) {
    return noClasses()
        .that()
        .resideInAPackage(root + ".transfers..")
        .should()
        .dependOnClassesThat(
            resideInAPackage(root + "..")
                .and(resideOutsideOfPackages(root + ".core..", root + ".transfers..")))
        .allowEmptyShould(true);
  }

  static ArchRule amazonOnlyInAdapters(String root) {
    return noClasses()
        .that()
        .resideOutsideOfPackage(root + ".server.aws..")
        .should()
        .dependOnClassesThat(
            resideInAnyPackage(
                "software.amazon..",
                "com.amazonaws..",
                "io.quarkus.amazon..",
                "io.quarkiverse.amazon.."))
        .allowEmptyShould(true);
  }

  /** Each transaction must say for which practice it works, so nothing else opens a connection. */
  static ArchRule oneWayToTheDatabase(String root) {
    return noClasses()
        .that()
        .haveNameNotMatching(
            Pattern.quote(root) + "\\.core\\.(database\\.Transactions|status\\.DatabaseStatus)")
        .should()
        .accessTargetWhere(opensAConnection())
        .allowEmptyShould(true);
  }

  /** Calls and references such as "database::getConnection", on every kind of these types. */
  private static DescribedPredicate<JavaAccess<?>> opensAConnection() {
    return DescribedPredicate.describe(
        "open a connection to the database",
        access -> {
          var owner = access.getTargetOwner();
          var name = access.getTarget().getName();
          return (owner.isAssignableTo(CommonDataSource.class)
                  || owner.isAssignableTo(Driver.class)
                  || owner.isEquivalentTo(DriverManager.class))
              && !name.startsWith("set")
              && (name.contains("onnect") || name.equals("unwrap"));
        });
  }

  /** The gate stands before the endpoints of JAX-RS, so nothing else may answer a request. */
  static ArchRule oneWayFromTheWeb(String root) {
    return noClasses()
        .that()
        .doNotHaveFullyQualifiedName(root + ".server.web.RequestGuard")
        .should()
        .dependOnClassesThat(
            resideInAnyPackage("io.vertx.ext.web..", "io.quarkus.vertx.http.runtime.filters.."))
        .allowEmptyShould(true);
  }

  /** Until one is needed. Then the gate and the list of endpoints must know it first. */
  static ArchRule noOtherKindOfEndpoint(String root) {
    return noClasses()
        .that()
        .resideInAPackage(root + "..")
        .should()
        .dependOnClassesThat(
            resideInAnyPackage(
                "io.quarkus.vertx.web..",
                "jakarta.servlet..",
                "jakarta.websocket..",
                "io.quarkus.websockets.."))
        .allowEmptyShould(true);
  }

  /** Whoever wants to send an email adds it to the outbox (AD-9). */
  static ArchRule oneWayToSendEmail(String root) {
    return noClasses()
        .that()
        .doNotHaveFullyQualifiedName(root + ".core.email.EmailWorker")
        .should()
        .accessTargetWhere(
            DescribedPredicate.describe(
                "send an email without the outbox",
                access ->
                    access.getTargetOwner().isAssignableTo(EmailSender.class)
                        && access.getTarget().getName().equals("send")))
        .allowEmptyShould(true);
  }

  static ArchRule oneClock(String root) {
    return noClasses()
        .that()
        .doNotHaveFullyQualifiedName(root + ".server.config.ClockProducer")
        .should()
        .accessTargetWhere(readsTheTimeItself())
        .allowEmptyShould(true);
  }

  private static DescribedPredicate<JavaAccess<?>> readsTheTimeItself() {
    return DescribedPredicate.describe(
        "read the time without the shared Clock",
        access -> {
          var target = access.getTarget();
          var owner = target.getOwner();
          var arguments =
              target instanceof AccessTarget.CodeUnitAccessTarget called
                  ? called.getRawParameterTypes()
                  : List.of();
          if (owner.getPackageName().startsWith("java.time")) {
            return target.getName().equals("now")
                    && arguments.stream().noneMatch(ArchitectureRules::isClock)
                || SYSTEM_CLOCK_TYPES.contains(owner.getName())
                    && SYSTEM_CLOCKS.contains(target.getName());
          }
          if (owner.isEquivalentTo(System.class)) {
            return target.getName().equals("currentTimeMillis");
          }
          if (owner.isEquivalentTo(Calendar.class)) {
            return target.getName().equals("getInstance");
          }
          return access instanceof JavaConstructorCall
              && arguments.isEmpty()
              && (owner.isEquivalentTo(Date.class)
                  || owner.isEquivalentTo(GregorianCalendar.class));
        });
  }

  private static boolean isClock(Object type) {
    return type instanceof JavaClass argument && argument.getName().equals("java.time.Clock");
  }
}
