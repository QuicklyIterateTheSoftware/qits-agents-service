package eu.wohlben.qits.agents.service.api;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.nullValue;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import eu.wohlben.qits.agents.runtime.SystemLeasesApi;
import eu.wohlben.qits.agents.service.entity.AgentMigration;
import eu.wohlben.qits.agents.service.entity.MigrationState;
import eu.wohlben.qits.agents.service.entity.ReportedState;
import eu.wohlben.qits.agents.service.events.ProjectAgentChanged;
import eu.wohlben.qits.agents.service.support.ContractCallers;
import eu.wohlben.qits.agents.service.support.FakeSystem;
import eu.wohlben.qits.agents.service.support.Fixtures;
import eu.wohlben.qits.eventstream.QitsEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.http.ContentType;
import io.restassured.specification.RequestSpecification;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The move doors (qits-3212): the operator's request and read, and the daemon's three. */
@QuarkusTest
class MigrationApiTest {

  static final String DEV = "/agents/api/projects/qits/agents/developer";

  static final String MIGRATION = DEV + "/migration";

  static final UUID DEVELOPER = UUID.fromString("8d4ef2a0-a4b5-46d7-8273-8e9fa0b1c2d4");

  static final UUID ELSEWHERE = UUID.fromString("0c0c0c0c-0000-4000-8000-00000000000c");

  @Inject Fixtures fixtures;

  FakeSystem system;

  List<QitsEvent> events;

  String admin;

  String self;

  UUID lease;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    events = Fixtures.recordEvents();
    system = Fixtures.system(new FakeSystem());
    fixtures.agent(DEVELOPER, "developer", 2);
    fixtures.reported(DEVELOPER, ReportedState.IDLE, 2, "session-1");
    lease = system.hold(DEVELOPER, "RUNNING", "h");
    fixtures.lease(DEVELOPER, lease);
    admin = ContractCallers.caller("the-admin", Roles.ADMIN);
    self = "Bearer qits_tok_migration-developer";
    ContractCallers.bearer(self, Fixtures.subject("qits", "developer"), Roles.AGENT);
  }

  private static RequestSpecification as(String authorization) {
    return given().header("Authorization", authorization);
  }

  private RequestSpecification json(String authorization, Object body) {
    return as(authorization).contentType(ContentType.JSON).body(body);
  }

  private AgentMigration staged(MigrationState state, byte[] bundle) {
    return fixtures.migration(
        UUID.randomUUID(), DEVELOPER, state, ELSEWHERE, null, false, bundle, Instant.now());
  }

  private int changes() {
    return Fixtures.of(events, ProjectAgentChanged.class).size();
  }

  // --- POST /migration --------------------------------------------------------------------------

  @Test
  void aMoveToATargetIsRequestedAndRead() {
    String id =
        json(admin, Map.of("targetId", ELSEWHERE.toString()))
            .post(MIGRATION)
            .then()
            .statusCode(202)
            .body("state", equalTo("REQUESTED"))
            .body("pinTargetId", equalTo(ELSEWHERE.toString()))
            .body("avoidTargetId", nullValue())
            .body("fromTargetId", equalTo(FakeSystem.TARGET.toString()))
            .body("force", equalTo(false))
            .body("findings", equalTo(List.of()))
            .body("hasBundle", equalTo(false))
            .body("requestedBy", equalTo("the-admin"))
            .extract()
            .path("id");
    assertEquals(1, changes(), "published, so the daemon reads launch at once");

    as(admin).get(MIGRATION).then().statusCode(200).body("id", equalTo(id));
    as(self)
        .get(DEV + "/launch")
        .then()
        .statusCode(200)
        .body("migration.id", equalTo(id))
        .body("migration.state", equalTo("REQUESTED"))
        .body("migration.force", equalTo(false));
  }

  @Test
  void aMoveWithNoBodyAvoidsTheTargetTheAgentRunsOn() {
    as(admin)
        .post(MIGRATION)
        .then()
        .statusCode(202)
        .body("pinTargetId", nullValue())
        .body("avoidTargetId", equalTo(FakeSystem.TARGET.toString()));
  }

  @Test
  void anEmptyJsonBodyIsNoBody() {
    json(admin, "{}").post(MIGRATION).then().statusCode(202).body("force", equalTo(false));
  }

  @Test
  void aBodyThatIsNoRequestIs400() {
    json(admin, "{\"targetId\":\"not-a-uuid\"}").post(MIGRATION).then().statusCode(400);
  }

  @Test
  void eachRefusalCarriesItsCode() {
    json(admin, Map.of("targetId", FakeSystem.TARGET.toString()))
        .post(MIGRATION)
        .then()
        .statusCode(409)
        .body("error", startsWith("ALREADY_THERE: "));
    json(admin, Map.of("targetId", FakeSystem.TARGET.toString(), "force", true))
        .post(MIGRATION)
        .then()
        .statusCode(409)
        .body("error", startsWith("ALREADY_THERE: "));

    fixtures.reported(DEVELOPER, ReportedState.BUSY, 2, "session-1");
    as(admin).post(MIGRATION).then().statusCode(409).body("error", startsWith("AGENT_BUSY: "));
    json(admin, Map.of("force", true)).post(MIGRATION).then().statusCode(202);

    as(admin)
        .post(MIGRATION)
        .then()
        .statusCode(409)
        .body("error", startsWith("MIGRATION_IN_PROGRESS: "));

    fixtures.retire(DEVELOPER);
    as(admin).post(MIGRATION).then().statusCode(409).body("error", startsWith("AGENT_RETIRED: "));
  }

  @Test
  void anAgentWithoutARunningLeaseIsMovedOnlyByForce() {
    system.move(lease, "QUEUED", null);
    system.leases.put(lease, placed(system.leases.get(lease), null));
    as(admin)
        .post(MIGRATION)
        .then()
        .statusCode(409)
        .body("error", startsWith("AGENT_NOT_RUNNING: "));

    fixtures.lease(DEVELOPER, null);
    as(admin)
        .post(MIGRATION)
        .then()
        .statusCode(409)
        .body("error", startsWith("AGENT_NOT_RUNNING: "));
    json(admin, Map.of("force", true))
        .post(MIGRATION)
        .then()
        .statusCode(202)
        .body("force", equalTo(true))
        .body("fromTargetId", nullValue())
        .body("avoidTargetId", nullValue());
  }

  @Test
  void anUnknownAgentIsNotFoundAndANeverMovedOneHasNoMove() {
    as(admin).post("/agents/api/projects/qits/agents/nobody/migration").then().statusCode(404);
    as(admin).get("/agents/api/projects/qits/agents/nobody/migration").then().statusCode(404);
    as(admin).get(MIGRATION).then().statusCode(404);
    as(self).get(DEV + "/launch").then().statusCode(200).body("migration", nullValue());
  }

  @Test
  void theNewestMoveIsRead() {
    fixtures.migration(
        UUID.randomUUID(), DEVELOPER, MigrationState.FAILED, null, null, false, null,
        Instant.parse("2026-11-01T00:00:00Z"));
    AgentMigration newest = staged(MigrationState.PACKED, new byte[] {1});
    as(admin)
        .get(MIGRATION)
        .then()
        .statusCode(200)
        .body("id", equalTo(newest.id.toString()))
        .body("state", equalTo("PACKED"))
        .body("hasBundle", equalTo(true));
  }

  // --- the bundle ------------------------------------------------------------------------------

  @Test
  void aBundleGoesUpAndComesBack() {
    AgentMigration move = staged(MigrationState.REQUESTED, null);
    byte[] bundle = new byte[11 * 1024 * 1024]; // over Quarkus' default 10 MiB body limit
    Arrays.fill(bundle, (byte) 7);
    bundle[0] = 1;

    as(self)
        .contentType("application/octet-stream")
        .body(bundle)
        .put(MIGRATION + "/bundle")
        .then()
        .statusCode(204);
    assertArrayEquals(bundle, fixtures.bundle(move.id));

    fixtures.migration(UUID.randomUUID(), DEVELOPER, MigrationState.DONE, null, null, false, null,
        Instant.parse("2026-11-01T00:00:00Z"));
    byte[] back =
        as(self)
            .get(MIGRATION + "/bundle")
            .then()
            .statusCode(200)
            .contentType("application/octet-stream")
            .extract()
            .asByteArray();
    assertArrayEquals(bundle, back);
  }

  @Test
  void aBundleOverTheCapIs413() {
    staged(MigrationState.REQUESTED, null);
    byte[] tooLarge = new byte[64 * 1024 * 1024 + 1];

    as(self)
        .contentType("application/octet-stream")
        .body(tooLarge)
        .put(MIGRATION + "/bundle")
        .then()
        .statusCode(413);
  }

  @Test
  void aBundleNeedsARequestedMoveAndIsServedOnlyWhileOneHoldsIt() {
    as(self)
        .contentType("application/octet-stream")
        .body(new byte[] {1})
        .put(MIGRATION + "/bundle")
        .then()
        .statusCode(409)
        .body("error", startsWith("NO_OPEN_MIGRATION: "));
    as(self).get(MIGRATION + "/bundle").then().statusCode(404);

    staged(MigrationState.PACKED, null);
    as(self)
        .contentType("application/octet-stream")
        .body(new byte[] {1})
        .put(MIGRATION + "/bundle")
        .then()
        .statusCode(409)
        .body("error", startsWith("MIGRATION_STATE_MISMATCH: "));
    as(self).get(MIGRATION + "/bundle").then().statusCode(404);
  }

  // --- the report ------------------------------------------------------------------------------

  @Test
  void readyPacksAndKeepsTheBundlesSession() {
    AgentMigration move = staged(MigrationState.REQUESTED, new byte[] {1, 2});

    json(self, Map.of("migrationId", move.id.toString(), "state", "READY", "findings",
            List.of("clean"), "sessionId", "session-7"))
        .put(MIGRATION + "/report")
        .then()
        .statusCode(200)
        .body("state", equalTo("PACKED"))
        .body("findings", equalTo(List.of("clean")))
        .body("bundleSessionId", equalTo("session-7"))
        .body("hasBundle", equalTo(true));
    assertEquals(0, changes(), "the sweep takes it on; the daemon needs no word");
  }

  @Test
  void readyWithoutABundleKeepsNoSession() {
    AgentMigration move = staged(MigrationState.REQUESTED, null);

    json(self, Map.of("migrationId", move.id.toString(), "state", "READY", "sessionId", "s"))
        .put(MIGRATION + "/report")
        .then()
        .statusCode(200)
        .body("bundleSessionId", nullValue());
  }

  @Test
  void refusedEndsTheMoveWithItsFindings() {
    AgentMigration move = staged(MigrationState.REQUESTED, null);

    json(self, Map.of("migrationId", move.id.toString(), "state", "REFUSED", "findings",
            List.of("uncommitted work")))
        .put(MIGRATION + "/report")
        .then()
        .statusCode(200)
        .body("state", equalTo("REFUSED"))
        .body("findings", equalTo(List.of("uncommitted work")));
    assertEquals(1, changes());
  }

  @Test
  void restoredEndsTheMoveAndDropsTheBundle() {
    AgentMigration move = staged(MigrationState.RESTORING, new byte[] {1});

    json(self, Map.of("migrationId", move.id.toString(), "state", "RESTORED"))
        .put(MIGRATION + "/report")
        .then()
        .statusCode(200)
        .body("state", equalTo("DONE"))
        .body("hasBundle", equalTo(false));
    assertNull(fixtures.bundle(move.id));
    assertEquals(1, changes());
  }

  @Test
  void aReportThatDoesNotFitIsRefused() {
    AgentMigration move = staged(MigrationState.REQUESTED, null);

    json(self, Map.of("migrationId", UUID.randomUUID().toString(), "state", "READY"))
        .put(MIGRATION + "/report")
        .then()
        .statusCode(409)
        .body("error", startsWith("NO_OPEN_MIGRATION: "));
    json(self, Map.of("migrationId", move.id.toString(), "state", "RESTORED"))
        .put(MIGRATION + "/report")
        .then()
        .statusCode(409)
        .body("error", startsWith("MIGRATION_STATE_MISMATCH: "));
    json(self, Map.of("migrationId", move.id.toString(), "state", "DONE"))
        .put(MIGRATION + "/report")
        .then()
        .statusCode(400);
    json(self, Map.of("state", "READY")).put(MIGRATION + "/report").then().statusCode(400);

    json(self, Map.of("migrationId", move.id.toString(), "state", "READY"))
        .put(MIGRATION + "/report")
        .then()
        .statusCode(200);
    json(self, Map.of("migrationId", move.id.toString(), "state", "READY"))
        .put(MIGRATION + "/report")
        .then()
        .statusCode(409)
        .body("error", startsWith("MIGRATION_STATE_MISMATCH: "));
  }

  private static SystemLeasesApi.Lease placed(SystemLeasesApi.Lease l, UUID target) {
    return new SystemLeasesApi.Lease(
        l.id(), l.slotType(), l.ownerRef(), l.workKey(), l.state(), l.specHash(), l.exitCode(),
        l.detail(), l.spec(), target);
  }
}
