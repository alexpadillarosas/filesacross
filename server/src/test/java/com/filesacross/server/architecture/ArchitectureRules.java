package com.filesacross.server.architecture;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackages;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.lang.ArchRule;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Set;

/** The AD-1 diagram and the one clock, for code under any root package. */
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
        oneClock(root));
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
