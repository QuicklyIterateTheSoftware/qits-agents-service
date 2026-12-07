package eu.wohlben.qits.agents.service.api;

import eu.wohlben.qits.agents.runtime.AgentMigrations;
import eu.wohlben.qits.agents.service.api.AgentsWire.MigrationDto;
import eu.wohlben.qits.agents.service.api.AgentsWire.MigrationReport;
import eu.wohlben.qits.agents.service.api.AgentsWire.MigrationRequest;
import eu.wohlben.qits.agents.service.control.Agents;
import eu.wohlben.qits.agents.service.control.AgentsException;
import eu.wohlben.qits.agents.service.control.Migrations;
import eu.wohlben.qits.agents.service.entity.AgentMigration;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.quarkus.security.identity.SecurityIdentity;
import jakarta.annotation.security.RolesAllowed;
import jakarta.inject.Inject;
import jakarta.ws.rs.Consumes;
import jakarta.ws.rs.GET;
import jakarta.ws.rs.HeaderParam;
import jakarta.ws.rs.POST;
import jakarta.ws.rs.PUT;
import jakarta.ws.rs.Path;
import jakarta.ws.rs.PathParam;
import jakarta.ws.rs.Produces;
import jakarta.ws.rs.core.HttpHeaders;
import jakarta.ws.rs.core.MediaType;
import jakarta.ws.rs.core.Response;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.eclipse.microprofile.openapi.annotations.Operation;
import org.eclipse.microprofile.openapi.annotations.media.Content;
import org.eclipse.microprofile.openapi.annotations.media.Schema;
import org.eclipse.microprofile.openapi.annotations.parameters.RequestBody;
import org.eclipse.microprofile.openapi.annotations.responses.APIResponse;
import org.jboss.logging.Logger;

/**
 * An agent's move to another execution target (qits-3212), {@code
 * /projects/{project}/agents/{name}/migration}; the flow is {@code runtime/AgentMigrations}'.
 *
 * <ul>
 *   <li>{@code POST} asks for a move: {@code qits:admin} and {@code qits:desk-admin} only — a move
 *       ends the agent's container and purges its work volume.
 *   <li>{@code GET} reads the agent's newest move: the class-level READ set.
 *   <li>{@code PUT /report}, {@code PUT /bundle} and {@code GET /bundle} are the daemon's: the
 *       runner set, {@code qits:agent} held to self ({@link SelfOrOperator}).
 * </ul>
 *
 * <p>Every 409 starts its text with a code ({@code CODE: why}): {@code AGENT_RETIRED}, {@code
 * MIGRATION_IN_PROGRESS}, {@code ALREADY_THERE}, {@code AGENT_BUSY}, {@code AGENT_NOT_RUNNING},
 * {@code NO_OPEN_MIGRATION}, {@code MIGRATION_STATE_MISMATCH} ({@code control/Migrations}).
 */
@Path("/projects/{project}/agents/{name}/migration")
@Produces(MediaType.APPLICATION_JSON)
@RolesAllowed({
  Roles.ADMIN,
  Roles.ADMIN_AGENT,
  Roles.DESK_ADMIN,
  Roles.DESK,
  Roles.AGENT,
  Roles.SYSTEM
})
public class MigrationResource {

  private static final Logger LOG = Logger.getLogger(MigrationResource.class);

  @Inject Agents agents;

  @Inject Migrations migrations;

  @Inject AgentMigrations moves;

  @Inject SecurityIdentity identity;

  @Inject ObjectMapper json;

  /** The largest bundle {@code PUT …/bundle} takes; {@code quarkus.http.limits.max-body-size} is above it. */
  @ConfigProperty(name = "qits.agents.migration.bundle-max-bytes", defaultValue = "67108864")
  int bundleMaxBytes;

  @POST
  @RolesAllowed({Roles.ADMIN, Roles.DESK_ADMIN})
  @Operation(
      operationId = "requestAgentMigration",
      summary = "Move the agent to another execution target")
  @APIResponse(responseCode = "202", description = "The move, REQUESTED")
  @APIResponse(responseCode = "400", description = "A body that is not a MigrationRequest")
  @APIResponse(responseCode = "403", description = "Neither qits:admin nor qits:desk-admin")
  @APIResponse(responseCode = "404", description = "The project declares no such agent")
  @APIResponse(
      responseCode = "409",
      description =
          "AGENT_RETIRED, MIGRATION_IN_PROGRESS, ALREADY_THERE, and unless forced AGENT_BUSY or"
              + " AGENT_NOT_RUNNING; the code starts the error text")
  @APIResponse(responseCode = "503", description = "qits-system could not be asked for the lease")
  @RequestBody(
      required = false,
      description = "Absent or empty: anywhere but where the agent runs, not forced",
      content =
          @Content(
              mediaType = MediaType.APPLICATION_JSON,
              schema = @Schema(implementation = MigrationRequest.class)))
  public Response request(
      @PathParam("project") String project, @PathParam("name") String name, byte[] body) {
    MigrationRequest request = requestOf(body);
    ProjectAgent agent = agent(project, name);
    boolean force = request != null && Boolean.TRUE.equals(request.force());
    AgentMigration migration =
        moves.request(
            agent,
            request == null ? null : request.targetId(),
            force,
            Callers.subject(identity));
    return Response.accepted(MigrationDto.of(migration)).build();
  }

  /**
   * The request's body, read here rather than by a JSON reader: the body may be absent, with no
   * {@code Content-Type} at all (a bare {@code POST}), which a typed parameter refuses with 415.
   */
  private MigrationRequest requestOf(byte[] body) {
    if (body == null || new String(body, StandardCharsets.UTF_8).isBlank()) {
      return null;
    }
    try {
      return json.readValue(body, MigrationRequest.class);
    } catch (IOException unreadable) {
      throw AgentsException.badRequest(
          "the body is {targetId?: uuid, force?: boolean}: "
              + (unreadable instanceof JsonProcessingException j
                  ? j.getOriginalMessage()
                  : unreadable.getMessage()));
    }
  }

  @GET
  @Operation(operationId = "getAgentMigration", summary = "The agent's newest move")
  @APIResponse(responseCode = "200", description = "The move")
  @APIResponse(
      responseCode = "404",
      description = "The project declares no such agent, or the agent was never moved")
  public MigrationDto get(@PathParam("project") String project, @PathParam("name") String name) {
    ProjectAgent agent = agent(project, name);
    return migrations
        .newest(agent.id)
        .map(MigrationDto::of)
        .orElseThrow(() -> AgentsException.notFound("agent " + name + " was never moved"));
  }

  // --- the daemon's doors: operators, or the agent itself ------------------------------------

  @PUT
  @Path("/report")
  @Consumes(MediaType.APPLICATION_JSON)
  @RolesAllowed({Roles.ADMIN, Roles.DESK_ADMIN, Roles.SYSTEM, Roles.AGENT})
  @Operation(
      operationId = "reportAgentMigration",
      summary = "The daemon's answer on the agent's open move")
  @APIResponse(responseCode = "200", description = "The move, as the report left it")
  @APIResponse(responseCode = "400", description = "No migrationId, or a state that is not READY, REFUSED or RESTORED")
  @APIResponse(responseCode = "403", description = "Another agent's credential")
  @APIResponse(responseCode = "404", description = "The project declares no such agent")
  @APIResponse(
      responseCode = "409",
      description =
          "NO_OPEN_MIGRATION: not the agent's open move; MIGRATION_STATE_MISMATCH: READY and REFUSED"
              + " fit a REQUESTED move, RESTORED a RESTORING one")
  public MigrationDto report(
      @PathParam("project") String project,
      @PathParam("name") String name,
      MigrationReport report) {
    ProjectAgent agent = self(project, name);
    if (report == null || report.migrationId() == null) {
      throw AgentsException.badRequest("a JSON body with migrationId and state is required");
    }
    Migrations.Report state = reportable(report.state());
    AgentMigration migration =
        migrations.report(agent.id, report.migrationId(), state, report.findings(), report.sessionId());
    LOG.infof(
        "agent %s/%s: move %s reported %s by %s",
        agent.projectSlug, agent.name, migration.id, state, Callers.subject(identity));
    return MigrationDto.of(migration);
  }

  @PUT
  @Path("/bundle")
  @Consumes(MediaType.APPLICATION_OCTET_STREAM)
  @RolesAllowed({Roles.ADMIN, Roles.DESK_ADMIN, Roles.SYSTEM, Roles.AGENT})
  @Operation(
      operationId = "putAgentMigrationBundle",
      summary = "The agent's packed state, for its REQUESTED move")
  @APIResponse(responseCode = "204", description = "Stored; a second upload replaces the first")
  @APIResponse(responseCode = "400", description = "An empty body")
  @APIResponse(responseCode = "403", description = "Another agent's credential")
  @APIResponse(responseCode = "404", description = "The project declares no such agent")
  @APIResponse(
      responseCode = "409",
      description = "NO_OPEN_MIGRATION, or MIGRATION_STATE_MISMATCH: the move is not REQUESTED")
  @APIResponse(
      responseCode = "413",
      description = "Larger than qits.agents.migration.bundle-max-bytes (64 MiB)")
  public void putBundle(
      @PathParam("project") String project,
      @PathParam("name") String name,
      @HeaderParam(HttpHeaders.CONTENT_LENGTH) Long contentLength,
      InputStream body) {
    ProjectAgent agent = self(project, name);
    if (contentLength != null && contentLength > bundleMaxBytes) {
      throw tooLarge(contentLength);
    }
    byte[] bytes;
    try {
      bytes = body == null ? new byte[0] : body.readNBytes(bundleMaxBytes + 1);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    if (bytes.length > bundleMaxBytes) {
      throw tooLarge(bytes.length);
    }
    if (bytes.length == 0) {
      throw AgentsException.badRequest("a bundle is a non-empty application/octet-stream body");
    }
    migrations.storeBundle(agent.id, bytes);
  }

  @GET
  @Path("/bundle")
  @Produces(MediaType.APPLICATION_OCTET_STREAM)
  @RolesAllowed({Roles.ADMIN, Roles.DESK_ADMIN, Roles.SYSTEM, Roles.AGENT})
  @Operation(
      operationId = "getAgentMigrationBundle",
      summary = "The packed state of the agent's open move, to restore")
  @APIResponse(responseCode = "200", description = "The bundle's bytes")
  @APIResponse(responseCode = "403", description = "Another agent's credential")
  @APIResponse(
      responseCode = "404",
      description = "No such agent, no open move, or the move holds no bundle")
  public Response bundle(@PathParam("project") String project, @PathParam("name") String name) {
    ProjectAgent agent = self(project, name);
    byte[] bundle =
        migrations
            .bundle(agent.id)
            .orElseThrow(() -> AgentsException.notFound("agent " + name + "'s open move holds no bundle"));
    return Response.ok(bundle, MediaType.APPLICATION_OCTET_STREAM_TYPE).build();
  }

  // --- helpers ---------------------------------------------------------------------------------

  private ProjectAgent agent(String project, String name) {
    return agents
        .find(project, name)
        .orElseThrow(
            () -> AgentsException.notFound("project " + project + " declares no agent " + name));
  }

  /** The agent, when the caller is an operator or the agent itself. */
  private ProjectAgent self(String project, String name) {
    ProjectAgent agent = agent(project, name);
    SelfOrOperator.check(identity, agent);
    return agent;
  }

  private AgentsException tooLarge(long bytes) {
    return AgentsException.tooLarge(
        "a bundle is at most " + bundleMaxBytes + " bytes, not " + bytes);
  }

  private static Migrations.Report reportable(String state) {
    if (state != null) {
      try {
        return Migrations.Report.valueOf(state.toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException unknown) {
        // answered below
      }
    }
    throw AgentsException.badRequest("state is READY, REFUSED or RESTORED, not " + state);
  }
}
