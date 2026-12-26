package com.filesacross.server.access;

import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaMethod;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import jakarta.ws.rs.HttpMethod;
import jakarta.ws.rs.Path;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Finds the endpoints in the compiled code, so that a new one can't be forgotten. */
final class Endpoints {

  record Endpoint(String method, String path, String operationId, Optional<Access> access) {

    /** With an ID that nothing has in each place for one. */
    String anyPath() {
      return path.replaceAll("\\{\\w+}", UUID.randomUUID().toString());
    }
  }

  private Endpoints() {}

  static List<Endpoint> all() {
    return in(
        new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("com.filesacross"));
  }

  static List<Endpoint> in(JavaClasses classes) {
    return classes.stream()
        .flatMap(type -> type.getMethods().stream())
        .filter(method -> httpMethod(method).isPresent())
        .map(method ->
            new Endpoint(
                httpMethod(method).orElseThrow(),
                path(method),
                method.getName(),
                method.tryGetAnnotationOfType(Access.class)))
        .toList();
  }

  private static Optional<String> httpMethod(JavaMethod method) {
    return method.getAnnotations().stream()
        .map(annotation -> annotation.getRawType())
        .filter(type -> type.isAnnotatedWith(HttpMethod.class))
        .map(type -> type.getAnnotationOfType(HttpMethod.class).value())
        .findFirst();
  }

  private static String path(JavaMethod method) {
    var ofMethod = method.tryGetAnnotationOfType(Path.class).map(Path::value).orElse("");
    return ("/" + ofClass(method.getOwner()) + "/" + ofMethod)
        .replaceAll("/+", "/")
        .replaceAll("(?<=.)/$", "");
  }

  private static String ofClass(JavaClass type) {
    return type.tryGetAnnotationOfType(Path.class).map(Path::value).orElse("");
  }
}
