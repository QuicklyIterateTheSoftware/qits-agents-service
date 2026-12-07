package eu.wohlben.qits.agents.service.api;

import static io.restassured.RestAssured.given;

import eu.wohlben.qits.agents.service.entity.MigrationState;
import eu.wohlben.qits.agents.service.entity.TurnKind;
import eu.wohlben.qits.agents.service.support.ContractCallers;
import eu.wohlben.qits.agents.service.support.Fixtures;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The design page's role matrix, door by door: no door answers an anonymous caller (401); the
 * four reads (the evaluation included) admit the whole READ set; the five runner doors (usage included, qits-2521) admit the operators (admin,
 * desk-admin, system) and the agent itself, and refuse any other {@code qits:agent} — another
 * agent's own credential included — and the rest of the READ set 403; {@code GET /me} answers only
 * an agent's credential.
 *
 * <p>The move doors (qits-3212): {@code POST …/migration} admits {@code qits:admin} and {@code
 * qits:desk-admin} only; {@code GET …/migration} the READ set; the daemon's three ({@code PUT
 * …/migration/report}, {@code PUT …/migration/bundle}, {@code GET …/migration/bundle}) the runner
 * set, held to self.
 */
@QuarkusTest
class RoleMatrixTest {

  static final String API = "/agents/api";

  static final String AGENT = API + "/projects/qits/agents/developer";

  static final UUID DEVELOPER = UUID.fromString("0b6f7a1e-2c3d-4e5f-8a9b-0c1d2e3f4a5b");

  static final UUID REVIEWER = UUID.fromString("1c7a8b2f-3d4e-4f60-9b0c-1d2e3f4a5b6c");

  static final UUID TURN = UUID.fromString("2d8b9c3a-4e5f-4071-8c1d-2e3f4a5b6c7d");

  /** The four reads: the three of the agents, and the evaluation (qits-2521). */
  static final List<String[]> READS =
      List.of(
          new String[] {"GET", API + "/projects/qits/agents"},
          new String[] {"GET", AGENT},
          new String[] {"GET", AGENT + "/claims"},
          new String[] {"GET", API + "/projects/qits/evaluation"},
          new String[] {"GET", AGENT + "/migration"});

  static final String MIGRATE = AGENT + "/migration";

  @Inject Fixtures fixtures;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    Fixtures.recordEvents();
    fixtures.agent(DEVELOPER, "developer", 2);
    fixtures.agent(REVIEWER, "reviewer", 1);
    fixtures.turn(
        TURN, DEVELOPER, 2, TurnKind.RECOVERY, "carry on", Instant.parse("2026-11-20T10:00:00Z"),
        null);
    // A finished move, so GET …/migration reads one and no daemon door finds an open one.
    fixtures.migration(
        UUID.fromString("3e9cad4b-0000-4000-8000-000000000001"), DEVELOPER, MigrationState.DONE,
        null, null, true, null, Instant.parse("2026-11-20T11:00:00Z"));
  }

  /**
   * The daemon's three move doors as {@code authorization}: admitted, each answers what an agent
   * with no open move gets (409, 409, 404); refused, each {@code refused}.
   */
  private static void migrationRunnerDoors(String authorization, Integer refused) {
    as(authorization)
        .contentType(ContentType.JSON)
        .body(Map.of("migrationId", UUID.randomUUID().toString(), "state", "READY"))
        .put(MIGRATE + "/report")
        .then()
        .statusCode(refused == null ? 409 : refused);
    as(authorization)
        .contentType("application/octet-stream")
        .body(new byte[] {1})
        .put(MIGRATE + "/bundle")
        .then()
        .statusCode(refused == null ? 409 : refused);
    as(authorization).get(MIGRATE + "/bundle").then().statusCode(refused == null ? 404 : refused);
  }

  /** {@code POST …/migration}, forced (the agents hold no lease), as {@code authorization}. */
  private static void migrate(String authorization, String agent, int status) {
    as(authorization)
        .contentType(ContentType.JSON)
        .body(Map.of("force", true))
        .post(API + "/projects/qits/agents/" + agent + "/migration")
        .then()
        .statusCode(status);
  }

  @Test
  void onlyAdminAndDeskAdminAskForAMove() {
    for (String role : List.of(Roles.AGENT, Roles.ADMIN_AGENT, Roles.DESK, Roles.SYSTEM)) {
      migrate(ContractCallers.caller("not-a-mover", role), "developer", 403);
    }
    migrate(self("developer"), "developer", 403);
    migrate(null, "developer", 401);
    migrate(ContractCallers.caller("a-stranger", "qits:something-else"), "developer", 403);
    migrate(ContractCallers.caller("the-admin", Roles.ADMIN), "developer", 202);
    migrate(ContractCallers.caller("the-desk-admin", Roles.DESK_ADMIN), "reviewer", 202);
  }

  @Test
  void theDaemonsMoveDoorsAreTheRunnerSetHeldToSelf() {
    migrationRunnerDoors(null, 401);
    for (String role : List.of(Roles.ADMIN, Roles.DESK_ADMIN, Roles.SYSTEM)) {
      migrationRunnerDoors(ContractCallers.caller("an-operator", role), null);
    }
    migrationRunnerDoors(self("developer"), null);
    migrationRunnerDoors(self("reviewer"), 403);
    migrationRunnerDoors(ContractCallers.caller("dev-qits-agent", Roles.AGENT), 403);
    for (String role : List.of(Roles.ADMIN_AGENT, Roles.DESK)) {
      migrationRunnerDoors(ContractCallers.caller("not-an-operator", role), 403);
    }
    migrationRunnerDoors(ContractCallers.caller("a-stranger", "qits:something-else"), 403);
  }

  static final Map<String, Object> USAGE =
      Map.of(
          "sessionId",
          "session-role-matrix",
          "messages",
          List.of(
              Map.of(
                  "messageId", "msg_role_matrix",
                  "model", "claude-opus-5-5",
                  "inputTokens", 1,
                  "at", "2026-11-25T10:00:00Z")));

  /** The five runner doors, called as {@code authorization}; each answers its status. */
  private static void runnerDoors(String authorization, int read, int write) {
    as(authorization).get(AGENT + "/turns").then().statusCode(read);
    as(authorization).get(AGENT + "/launch").then().statusCode(read);
    as(authorization).post(AGENT + "/turns/" + TURN + "/delivered").then().statusCode(write);
    as(authorization)
        .contentType(ContentType.JSON)
        .body(Map.of("generation", 2, "state", "IDLE"))
        .put(AGENT + "/report")
        .then()
        .statusCode(write);
    as(authorization)
        .contentType(ContentType.JSON)
        .body(USAGE)
        .post(AGENT + "/usage")
        .then()
        .statusCode(write);
  }

  private static RequestSpecification as(String authorization) {
    return authorization == null ? given() : given().header("Authorization", authorization);
  }

  private static String self(String name) {
    String bearer = "Bearer qits_tok_role-matrix-" + name;
    ContractCallers.bearer(bearer, Fixtures.subject("qits", name), Roles.AGENT);
    return bearer;
  }

  @Test
  void noDoorAnswersAnAnonymousCaller() {
    for (String[] door : READS) {
      given().request(door[0], door[1]).then().statusCode(401);
    }
    runnerDoors(null, 401, 401);
    given().get(API + "/me").then().statusCode(401);
  }

  @Test
  void theReadSetReadsEveryRead() {
    for (String role :
        List.of(
            Roles.ADMIN, Roles.ADMIN_AGENT, Roles.DESK_ADMIN, Roles.DESK, Roles.AGENT, Roles.SYSTEM)) {
      String caller = ContractCallers.caller("a-" + role.replace(':', '-'), role);
      for (String[] door : READS) {
        as(caller).request(door[0], door[1]).then().statusCode(200);
      }
    }
  }

  @Test
  void theOperatorsDriveTheRunnerDoors() {
    for (String role : List.of(Roles.ADMIN, Roles.DESK_ADMIN, Roles.SYSTEM)) {
      runnerDoors(ContractCallers.caller("an-operator", role), 200, 204);
    }
  }

  @Test
  void theAgentItselfDrivesItsRunnerDoors() {
    runnerDoors(self("developer"), 200, 204);
  }

  @Test
  void anotherAgentsCredentialIsRefusedTheRunnerDoors() {
    runnerDoors(self("reviewer"), 403, 403);
  }

  @Test
  void anAgentThatIsNoAgentsCredentialIsRefusedTheRunnerDoors() {
    runnerDoors(ContractCallers.caller("dev-qits-agent", Roles.AGENT), 403, 403);
  }

  @Test
  void theRestOfTheReadSetIsRefusedTheRunnerDoors() {
    for (String role : List.of(Roles.ADMIN_AGENT, Roles.DESK)) {
      runnerDoors(ContractCallers.caller("not-an-operator", role), 403, 403);
    }
  }

  @Test
  void aRoleOutsideEverySetIsRefusedEverywhere() {
    String stranger = ContractCallers.caller("a-stranger", "qits:something-else");
    for (String[] door : READS) {
      as(stranger).request(door[0], door[1]).then().statusCode(403);
    }
    runnerDoors(stranger, 403, 403);
    as(stranger).get(API + "/me").then().statusCode(403);
  }

  @Test
  void meAnswersOnlyAnAgentsCredential() {
    as(self("developer")).get(API + "/me").then().statusCode(200);
    as(ContractCallers.caller("the-admin", Roles.ADMIN)).get(API + "/me").then().statusCode(404);
    as(ContractCallers.caller("dev-qits-agent", Roles.AGENT))
        .get(API + "/me")
        .then()
        .statusCode(404);
    as(ContractCallers.caller("the-desk", Roles.DESK)).get(API + "/me").then().statusCode(403);
  }
}
