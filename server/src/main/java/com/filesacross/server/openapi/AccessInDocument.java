package com.filesacross.server.openapi;

import com.filesacross.server.access.Access;
import com.filesacross.server.web.Problem;
import io.quarkus.smallrye.openapi.OpenApiFilter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.microprofile.openapi.OASFactory;
import org.eclipse.microprofile.openapi.OASFilter;
import org.eclipse.microprofile.openapi.models.OpenAPI;
import org.eclipse.microprofile.openapi.models.Operation;
import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.IndexView;

/**
 * Copies {@link Access} to the API documents, matched by operation ID, which is the method name.
 * Every call of a visitor can also be one too many, which no endpoint says itself, because the
 * answer comes before it: see {@link com.filesacross.server.web.ProblemCode#TOO_MANY_CALLS}.
 */
@OpenApiFilter(stages = OpenApiFilter.RunStage.BUILD)
public class AccessInDocument implements OASFilter {

  static final String SIGN_IN = "x-sign-in";
  static final String ROLES = "x-roles";

  private final Map<String, AnnotationInstance> accessByOperation = new HashMap<>();

  public AccessInDocument(IndexView index) {
    for (var access : index.getAnnotations(Access.class)) {
      accessByOperation.put(access.target().asMethod().name(), access);
    }
  }

  @Override
  public void filterOpenAPI(OpenAPI document) {
    if (document.getPaths() == null) {
      return;
    }
    document
        .getPaths()
        .getPathItems()
        .forEach((path, item) -> {
          if (path.startsWith("/api/visitor/")) {
            item.getOperations().values().forEach(AccessInDocument::addTooManyCalls);
          }
        });
  }

  private static void addTooManyCalls(Operation operation) {
    var words = "too-many-calls from this address in this minute. Retry-After says for how long";
    var other = operation.getResponses().getAPIResponse("429");
    if (other != null) {
      if (!other.getDescription().contains(words)) {
        other.setDescription(other.getDescription() + ". Or " + words);
      }
      return;
    }
    operation
        .getResponses()
        .addAPIResponse(
            "429",
            OASFactory.createAPIResponse()
                .description(words)
                .content(
                    OASFactory.createContent()
                        .addMediaType(
                            Problem.MEDIA_TYPE,
                            OASFactory.createMediaType()
                                .schema(
                                    OASFactory.createSchema()
                                        .ref("#/components/schemas/Problem")))));
  }

  @Override
  public Operation filterOperation(Operation operation) {
    var access = accessByOperation.get(operation.getOperationId());
    if (access != null) {
      var roles = access.value("roles");
      operation.addExtension(SIGN_IN, access.value("signIn").asEnum());
      operation.addExtension(
          ROLES, roles == null ? List.of() : Arrays.asList(roles.asStringArray()));
    }
    return operation;
  }
}
