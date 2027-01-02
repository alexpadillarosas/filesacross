package com.filesacross.server.architecture;

import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideInAnyPackage;
import static com.tngtech.archunit.core.domain.JavaClass.Predicates.resideOutsideOfPackages;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.classes;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import com.filesacross.core.access.Grants;
import com.filesacross.core.email.EmailSender;
import com.filesacross.core.email.Outbox;
import com.filesacross.core.files.FileStore;
import com.filesacross.core.files.UploadStore;
import com.filesacross.core.history.History;
import com.filesacross.transfers.requests.Disposal;
import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.AccessTarget;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaConstructorCall;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ArchRule;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.constantpool.Utf8Entry;
import java.sql.Driver;
import java.sql.DriverManager;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Date;
import java.util.GregorianCalendar;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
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

  /** A place in a text that is filled in at run time, in a class file and in a text to format. */
  private static final String LATER = "(\\x{1}|%(\\d+\\$)?s)";

  /**
   * SQL that writes Requests. A table whose name comes only at run time counts too, because nobody
   * can see which one it is. The moment of the signature belongs to them.
   */
  private static final Pattern WRITES_REQUESTS =
      Pattern.compile(
          "\\b(insert\\s+into|update|delete\\s+from|merge\\s+into|copy|truncate(\\s+table)?)\\s+(only\\s+)?"
              + "(\"?transfers\"?\\s*\\.\\s*)?(\"?(request\\b|"
              + LATER
              + ")|$)|\\bset\\b[^;]*\\bsigned_at\"?\\s*=",
          Pattern.CASE_INSENSITIVE);

  private static final String DELETES_ONE = "DELETE FROM transfers.request WHERE id = ?";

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
        oneWayToSendEmail(root),
        oneWayToFiles(root),
        nobodyElseUsesTheStandInForScans(root),
        oneWayToUploads(root),
        oneWriterOfRequests(root),
        onlyTheDeletionForgets(root),
        onlyTheCommandDeletes(root),
        theCheckOfFilesKnowsNothingElse(root),
        nothingElseReadsUncheckedFiles(root));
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

  /**
   * Whoever wants to store or read a file asks the vault, which knows what it must be (AD-7). The
   * stand-in for scans on this computer is the one exception, and only to write and read. It takes
   * the place of a program that isn't Java, and that writes the file itself in production. What the
   * database says about that file goes through the vault in both.
   */
  static ArchRule oneWayToFiles(String root) {
    var standIn = standInForScans(root);
    return noClasses()
        .that()
        .doNotHaveFullyQualifiedName(root + ".core.files.FileVault")
        .should()
        .accessTargetWhere(
            DescribedPredicate.describe(
                "reach files without the vault",
                access ->
                    access.getTargetOwner().isAssignableTo(FileStore.class)
                        && (access.getOriginOwner().getFullName().equals(standIn)
                                ? Set.of("remove", "lock")
                                : Set.of("add", "read", "remove", "lock"))
                            .contains(access.getTarget().getName())))
        .allowEmptyShould(true);
  }

  private static String standInForScans(String root) {
    return root + ".server.files.LocalScanStore";
  }

  /** Only the one that chooses it, and it never does in production: UploadStoreProducerTest. */
  static ArchRule nobodyElseUsesTheStandInForScans(String root) {
    return noClasses()
        .that()
        .doNotHaveFullyQualifiedName(standInForScans(root))
        .and()
        .doNotHaveFullyQualifiedName(root + ".server.files.UploadStoreProducer")
        .should()
        .dependOnClassesThat()
        .haveFullyQualifiedName(standInForScans(root))
        .allowEmptyShould(true);
  }

  /**
   * The same for files that browsers send. The two that may ask are the one that knows what each
   * file must be, and the one that removes it until nothing is left.
   */
  static ArchRule oneWayToUploads(String root) {
    return noClasses()
        .that()
        .doNotHaveFullyQualifiedName(root + ".core.files.IncomingFiles")
        .and()
        .doNotHaveFullyQualifiedName(root + ".core.files.RemovalWork")
        .should()
        .accessTargetWhere(
            DescribedPredicate.describe(
                "ask the store of incoming files",
                access ->
                    access.getTargetOwner().isAssignableTo(UploadStore.class)
                        && Set.of("start", "sign", "parts", "complete", "find", "cancel")
                            .contains(access.getTarget().getName())))
        .allowEmptyShould(true);
  }

  /**
   * AD-5: only the lifecycle writes a Request, and with it a status. The database refuses a change
   * that isn't in the status table, whoever makes it. The deletion may say one thing: that one is
   * gone.
   */
  static ArchRule oneWriterOfRequests(String root) {
    var lifecycle = root + ".transfers.requests.RequestLifecycle";
    var disposal = root + ".transfers.requests.Disposal";
    return classes()
        .that()
        .doNotHaveFullyQualifiedName(lifecycle)
        .should(
            new ArchCondition<JavaClass>("leave the writing of Requests to " + lifecycle) {
              @Override
              public void check(JavaClass type, ConditionEvents events) {
                for (var text : textsIn(type)) {
                  if (WRITES_REQUESTS.matcher(text).find()
                      && !(type.getName().equals(disposal) && text.equals(DELETES_ONE))) {
                    events.add(
                        SimpleConditionEvent.violated(type, type.getName() + " holds: " + text));
                  }
                }
              }
            })
        .allowEmptyShould(true);
  }

  /** AD-6: the parts of core that delete for good work only for the deletion. */
  static ArchRule onlyTheDeletionForgets(String root) {
    return noClasses()
        .that()
        .doNotHaveFullyQualifiedName(root + ".transfers.requests.Disposal")
        .should()
        .accessTargetWhere(
            DescribedPredicate.describe(
                "delete for good",
                access ->
                    Stream.of(History.class, Grants.class, Outbox.class)
                            .anyMatch(access.getTargetOwner()::isEquivalentTo)
                        && access.getTarget().getName().equals("delete")))
        .allowEmptyShould(true);
  }

  /** And only the private command starts it, never the running server. */
  static ArchRule onlyTheCommandDeletes(String root) {
    return noClasses()
        .that()
        .haveNameNotMatching(
            Pattern.quote(root)
                + "\\.(transfers\\.requests\\.Disposal|server\\.disposal\\.DisposeCommand)(\\$.*)?")
        .should()
        .dependOnClassesThat()
        .areAssignableTo(Disposal.class)
        .allowEmptyShould(true);
  }

  /**
   * The program that looks into files nobody has checked yet needs no setting, no database and no
   * other code of the product, so a file that takes it over finds none of them.
   */
  static ArchRule theCheckOfFilesKnowsNothingElse(String root) {
    return noClasses()
        .that()
        .resideInAPackage(root + ".transfers.filecheck..")
        .should()
        .dependOnClassesThat(
            resideOutsideOfPackages(
                root + ".transfers.filecheck..",
                "java..",
                "javax.xml.stream..",
                "org.apache.pdfbox..",
                // The part of PDFBox for fonts, which it takes as they are.
                "org.apache.fontbox.."))
        .orShould()
        .dependOnClassesThat(resideInAnyPackage("java.net..", "java.sql.."))
        .allowEmptyShould(true);
  }

  /** It is started as a program of its own, so the server never looks into such a file itself. */
  static ArchRule nothingElseReadsUncheckedFiles(String root) {
    return noClasses()
        .that()
        .resideOutsideOfPackage(root + ".transfers.filecheck..")
        .should()
        .dependOnClassesThat(resideInAPackage(root + ".transfers.filecheck.."))
        .allowEmptyShould(true);
  }

  /** Each text that the class file holds, also those that the compiler put together. */
  private static List<String> textsIn(JavaClass type) {
    var file = type.getSource().orElseThrow().getUri();
    try (var content = file.toURL().openStream()) {
      var texts = new ArrayList<String>();
      for (var entry : ClassFile.of().parse(content.readAllBytes()).constantPool()) {
        if (entry instanceof Utf8Entry text) {
          texts.add(text.stringValue());
        }
      }
      return texts;
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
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
