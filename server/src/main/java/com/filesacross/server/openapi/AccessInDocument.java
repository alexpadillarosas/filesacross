package com.filesacross.server.openapi;

import com.filesacross.server.access.Access;
import io.quarkus.smallrye.openapi.OpenApiFilter;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.eclipse.microprofile.openapi.OASFilter;
import org.eclipse.microprofile.openapi.models.Operation;
import org.jboss.jandex.AnnotationInstance;
import org.jboss.jandex.IndexView;

/**
 * Copies {@link Access} to the API documents, matched by operation ID, which is the method name.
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
