package com.filesacross.server.visitor;

import com.filesacross.core.status.DatabaseStatus;
import com.filesacross.server.access.Access;
import com.filesacross.server.access.SignIn;
import com.filesacross.server.web.Problem;
import com.filesacross.server.web.SystemStatus;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.MediaType;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.openapi.annotations.extensions.Extension;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;

@Path("/api/visitor/status")
@Extension(name = "x-smallrye-profile-visitor", value = "")
public class VisitorStatusResource {

  private final DatabaseStatus database;
  private final String version;

  VisitorStatusResource(
      DatabaseStatus database, @ConfigProperty(name = "filesacross.version") String version) {
    this.database = database;
    this.version = version;
  }

  @GET
  @Produces(MediaType.APPLICATION_JSON)
  @Access(signIn = SignIn.NONE)
  @APIResponse(
      responseCode = "200",
      description = "The system is running",
      content = @Content(schema = @Schema(implementation = SystemStatus.class)))
  @APIResponse(
      responseCode = "503",
      description = "database-unavailable",
      content =
          @Content(
              mediaType = Problem.MEDIA_TYPE,
              schema = @Schema(implementation = Problem.class)))
  public SystemStatus getVisitorStatus() {
    return SystemStatus.when(database.isAnswering(), version);
  }
}
