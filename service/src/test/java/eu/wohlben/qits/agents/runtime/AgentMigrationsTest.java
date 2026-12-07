package eu.wohlben.qits.agents.runtime;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import eu.wohlben.qits.agents.service.control.Migrations;
import eu.wohlben.qits.agents.service.entity.AgentMigration;
import eu.wohlben.qits.agents.service.entity.MigrationState;
import eu.wohlben.qits.agents.service.entity.ReportedState;
import eu.wohlben.qits.agents.service.events.ProjectAgentChanged;
import eu.wohlben.qits.agents.service.support.FakeSystem;
import eu.wohlben.qits.agents.service.support.FakeTrustAnchors;
import eu.wohlben.qits.agents.service.support.Fixtures;
import eu.wohlben.qits.eventstream.QitsEvent;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * An agent's move to another target (qits-3212), sweep by sweep against a fake qits-system: the
 * daemon's READY, the lease ended, the work volume purged, the new lease placed, the daemon's
 * RESTORED — and the ordinary runtime holding off the agent while the move owns its lease.
 */
@QuarkusTest
class AgentMigrationsTest {

  static final UUID DEVELOPER = UUID.fromString("55555555-5555-4555-8555-555555555555");

  static final UUID ELSEWHERE = UUID.fromString("0b0b0b0b-0000-4000-8000-00000000000b");

  static final byte[] BUNDLE = "packed state".getBytes(StandardCharsets.UTF_8);

  @Inject AgentLeaseSweep sweep;

  @Inject AgentMigrations moves;

  @Inject AgentLeases leases;

  @Inject Migrations migrations;

  @Inject Fixtures fixtures;

  FakeSystem system;

  List<QitsEvent> events;

  UUID lease;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    events = Fixtures.recordEvents();
    system = Fixtures.system(new FakeSystem());
    Fixtures.trustAnchors(new FakeTrustAnchors());
    fixtures.agent(DEVELOPER, "developer", 1);
    fixtures.reported(DEVELOPER, ReportedState.IDLE, 1, "session-1");
  }

  /** The agent runs: a RUNNING lease on {@link FakeSystem#TARGET} whose spec is the current one. */
  private UUID running() {
    sweep.sweep();
    lease = fixtures.read(DEVELOPER).leaseId;
    system.move(lease, "RUNNING", null);
    system.leases.put(
        lease,
        withTarget(system.leases.get(lease), FakeSystem.TARGET));
    system.calls.clear();
    system.placements.clear();
    return lease;
  }

  private static SystemLeasesApi.Lease withTarget(SystemLeasesApi.Lease l, UUID target) {
    return new SystemLeasesApi.Lease(
        l.id(), l.slotType(), l.ownerRef(), l.workKey(), l.state(), l.specHash(), l.exitCode(),
        l.detail(), l.spec(), target);
  }

  private AgentMigration request(UUID target, boolean force) {
    return moves.request(fixtures.read(DEVELOPER), target, force, "an-operator");
  }

  private AgentMigration row(UUID id) {
    return migrations.byId(id).orElseThrow();
  }

  private int changes() {
    return Fixtures.of(events, ProjectAgentChanged.class).size();
  }

  @Test
  void theHappyPathSweepBySweep() {
    running();
    AgentMigration move = request(ELSEWHERE, false);
    assertEquals(MigrationState.REQUESTED, move.state);
    assertEquals(ELSEWHERE, move.pinTargetId);
    assertNull(move.avoidTargetId);
    assertEquals(FakeSystem.TARGET, move.fromTargetId);
    assertEquals(1, changes(), "the request is published, so the daemon reads launch at once");

    sweep.sweep();
    assertEquals(MigrationState.REQUESTED, row(move.id).state, "waits for the daemon");
    assertEquals(List.of(), system.writes(), "and sends nothing");

    migrations.storeBundle(DEVELOPER, BUNDLE);
    migrations.report(DEVELOPER, move.id, Migrations.Report.READY, List.of("clean"), "session-9");
    assertEquals(MigrationState.PACKED, row(move.id).state);
    assertEquals("session-9", row(move.id).bundleSessionId);

    sweep.sweep();
    assertEquals(MigrationState.MOVING, row(move.id).state);
    assertEquals(List.of(lease), system.writes("end").stream().map(FakeSystem.Call::leaseId).toList());
    assertEquals(List.of(DEVELOPER), system.writes("purge").stream().map(FakeSystem.Call::agentId).toList());
    assertNull(fixtures.read(DEVELOPER).leaseId, "the ended lease is forgotten");
    assertEquals(List.of(), system.writes("create"), "no lease is asked for before the purge");

    sweep.sweep();
    assertEquals(MigrationState.RESTORING, row(move.id).state);
    assertEquals(
        List.of(new FakeSystem.Placement(DEVELOPER, ELSEWHERE, null)), system.placements);
    UUID moved = fixtures.read(DEVELOPER).leaseId;
    assertNotNull(moved);
    assertFalse(moved.equals(lease));

    sweep.sweep();
    assertEquals(1, system.writes("create").size(), "RESTORING: the ordinary runtime, no re-ask");

    int before = changes();
    AgentMigration done = migrations.report(DEVELOPER, move.id, Migrations.Report.RESTORED, null, null);
    assertEquals(MigrationState.DONE, done.state);
    assertFalse(row(move.id).hasBundle);
    assertNull(fixtures.bundle(move.id), "the bundle is dropped");
    assertEquals(List.of("clean"), List.of(row(move.id).findings));
    assertEquals(before + 1, changes());
    assertTrue(migrations.open(DEVELOPER).isEmpty());
  }

  @Test
  void withoutATargetTheNewLeaseAvoidsTheOneItRanOn() {
    running();
    AgentMigration move = request(null, false);
    assertNull(move.pinTargetId);
    assertEquals(FakeSystem.TARGET, move.avoidTargetId);

    migrations.report(DEVELOPER, move.id, Migrations.Report.READY, null, null);
    sweep.sweep();
    sweep.sweep();

    assertEquals(MigrationState.RESTORING, row(move.id).state);
    assertEquals(
        List.of(new FakeSystem.Placement(DEVELOPER, null, FakeSystem.TARGET)), system.placements);
  }

  @Test
  void aVolumeStillInUseIsPurgedAgainOnTheNextSweep() {
    running();
    AgentMigration move = request(ELSEWHERE, false);
    migrations.report(DEVELOPER, move.id, Migrations.Report.READY, null, null);
    system.purgeStatus = 409;

    sweep.sweep();
    assertEquals(MigrationState.PACKED, row(move.id).state);
    sweep.sweep();
    assertEquals(MigrationState.PACKED, row(move.id).state);
    assertEquals(2, system.writes("purge").size());
    assertEquals(1, system.writes("end").size(), "the lease is ended once");
    assertEquals(List.of(), system.writes("create"));

    system.purgeStatus = 202;
    sweep.sweep();
    assertEquals(MigrationState.MOVING, row(move.id).state);
  }

  @Test
  void noVolumeToPurgeIsAsGoodAsPurged() {
    running();
    AgentMigration move = request(ELSEWHERE, false);
    migrations.report(DEVELOPER, move.id, Migrations.Report.READY, null, null);
    system.purgeStatus = 404;

    sweep.sweep();

    assertEquals(MigrationState.MOVING, row(move.id).state);
  }

  @Test
  void aDaemonThatNeverAnswersFailsTheMove() {
    running();
    AgentMigration move = request(ELSEWHERE, false);
    fixtures.backdate(move.id, Duration.ofMinutes(6));
    int before = changes();

    sweep.sweep();

    AgentMigration failed = row(move.id);
    assertEquals(MigrationState.FAILED, failed.state);
    assertEquals("the daemon did not answer", failed.detail);
    assertEquals(before + 1, changes(), "the daemon hears it failed");
    assertEquals(List.of(), system.writes(), "the lease is left alone");
    assertEquals(lease, fixtures.read(DEVELOPER).leaseId);
  }

  @Test
  void aForcedMoveGoesOnWithoutTheDaemonsAnswer() {
    running();
    AgentMigration move = request(ELSEWHERE, true);

    sweep.sweep();
    assertEquals(MigrationState.REQUESTED, row(move.id).state, "the daemon still gets its time");

    fixtures.backdate(move.id, Duration.ofMinutes(6));
    sweep.sweep();
    assertEquals(MigrationState.PACKED, row(move.id).state);
    assertTrue(row(move.id).detail.contains("did not answer"));
  }

  @Test
  void aForcedMoveOfAnAgentWithNoRunningLeaseIsPackedAtOnce() {
    AgentMigration move = request(ELSEWHERE, true);
    assertNull(move.fromTargetId);

    sweep.sweep();
    assertEquals(MigrationState.PACKED, row(move.id).state);
    sweep.sweep();
    assertEquals(MigrationState.MOVING, row(move.id).state);
    assertEquals(List.of(), system.writes("end"), "no lease to end");
    assertEquals(1, system.writes("purge").size());
    sweep.sweep();
    assertEquals(MigrationState.RESTORING, row(move.id).state);
    assertEquals(
        List.of(new FakeSystem.Placement(DEVELOPER, ELSEWHERE, null)), system.placements);
  }

  @Test
  void aRefusedMoveLeavesTheLeaseAndTheRuntimeCarriesOn() {
    running();
    AgentMigration move = request(ELSEWHERE, false);
    int before = changes();

    AgentMigration refused =
        migrations.report(
            DEVELOPER, move.id, Migrations.Report.REFUSED, List.of("uncommitted work in qits-1"), null);

    assertEquals(MigrationState.REFUSED, refused.state);
    assertArrayEquals(new String[] {"uncommitted work in qits-1"}, row(move.id).findings);
    assertEquals(before + 1, changes(), "the daemon hears it, and relaunches");
    sweep.sweep();
    assertEquals(List.of(), system.writes(), "the lease is untouched");

    system.move(lease, "EXITED", 1);
    sweep.sweep();
    assertEquals(1, system.writes("create").size(), "ordinary re-leasing resumes");
    assertEquals(List.of(new FakeSystem.Placement(DEVELOPER, null, null)), system.placements);
  }

  @Test
  void whileTheMoveHoldsTheLeaseTheRuntimeNeitherAsksNorRolls() {
    running();
    // A stale spec hash: the ordinary sweep would roll it.
    system.leases.put(
        lease,
        new SystemLeasesApi.Lease(
            lease, "AGENT", DEVELOPER.toString(), "agent-" + DEVELOPER, "RUNNING", "stale", null,
            null, null, FakeSystem.TARGET));
    AgentMigration move = request(ELSEWHERE, false);

    sweep.sweep();
    assertEquals(List.of(), system.writes(), "REQUESTED: no roll");

    system.move(lease, "EXITED", 1);
    sweep.sweep();
    assertEquals(List.of(), system.writes(), "REQUESTED: an exited lease is not re-asked");

    migrations.report(DEVELOPER, move.id, Migrations.Report.READY, null, null);
    system.purgeStatus = 409;
    sweep.sweep();
    assertEquals(MigrationState.PACKED, row(move.id).state);
    assertEquals(List.of(), system.writes("create"), "PACKED: no lease is asked for");
    assertEquals(List.of(), system.writes("roll"));

    system.purgeStatus = 202;
    sweep.sweep();
    assertEquals(MigrationState.MOVING, row(move.id).state);
    assertTrue(leases.apply(fixtures.read(DEVELOPER)).isEmpty(), "MOVING: apply holds off");
    assertEquals(List.of(), system.writes("create"));

    sweep.sweep();
    assertEquals(1, system.writes("create").size(), "only the move asks, once");
    assertEquals(List.of(), system.writes("roll"));
  }

  @Test
  void aPackedStepRepeatedAfterACrashConverges() {
    running();
    AgentMigration move = request(ELSEWHERE, false);
    migrations.report(DEVELOPER, move.id, Migrations.Report.READY, null, null);
    system.endAnswersEnding = true;

    sweep.sweep();
    assertEquals(MigrationState.PACKED, row(move.id).state);
    assertEquals(lease, fixtures.read(DEVELOPER).leaseId, "ENDING: still named");
    assertEquals(List.of(), system.writes("purge"));

    sweep.sweep();
    assertEquals(1, system.writes("end").size(), "an ENDING lease is read, not ended again");

    system.move(lease, "ENDED", null);
    sweep.sweep();
    assertEquals(MigrationState.MOVING, row(move.id).state);
    assertNull(fixtures.read(DEVELOPER).leaseId);

    // A crash after the purge and before the row moved: the step taken again purges again.
    migrations.move(move.id, MigrationState.MOVING, MigrationState.PACKED, null);
    system.purgeStatus = 404;
    sweep.sweep();
    assertEquals(MigrationState.MOVING, row(move.id).state);
    assertEquals(1, system.writes("end").size());
  }

  @Test
  void aMovingStepRepeatedAfterACrashConverges() {
    AgentMigration move =
        fixtures.migration(
            UUID.randomUUID(), DEVELOPER, MigrationState.MOVING, ELSEWHERE, null, false, null,
            Instant.now());
    // A crash between the create and the store: qits-system holds the lease no row names.
    UUID orphan = system.hold(DEVELOPER, "QUEUED", "h");

    sweep.sweep();
    assertEquals(MigrationState.RESTORING, row(move.id).state);
    assertEquals(orphan, fixtures.read(DEVELOPER).leaseId, "LEASE_EXISTS: adopted");

    // A crash between the store and the row's move: the step taken again asks nothing.
    migrations.move(move.id, MigrationState.RESTORING, MigrationState.MOVING, null);
    int creates = system.writes("create").size();
    sweep.sweep();
    assertEquals(MigrationState.RESTORING, row(move.id).state);
    assertEquals(creates, system.writes("create").size());
  }

  @Test
  void aFailedContainerWhileRestoringIsLeasedAgainWhereTheMoveSays() {
    UUID failed = system.hold(DEVELOPER, "FAILED", "h");
    fixtures.lease(DEVELOPER, failed);
    fixtures.migration(
        UUID.randomUUID(), DEVELOPER, MigrationState.RESTORING, ELSEWHERE, null, false, BUNDLE,
        Instant.now());

    sweep.sweep();

    assertEquals(List.of(failed), system.writes("end").stream().map(FakeSystem.Call::leaseId).toList());
    assertEquals(
        List.of(new FakeSystem.Placement(DEVELOPER, ELSEWHERE, null)), system.placements);
  }

  @Test
  void aRetiredAgentsMoveFails() {
    AgentMigration move =
        fixtures.migration(
            UUID.randomUUID(), DEVELOPER, MigrationState.PACKED, ELSEWHERE, null, false, null,
            Instant.now());
    fixtures.retire(DEVELOPER);

    sweep.sweep();

    assertEquals(MigrationState.FAILED, row(move.id).state);
    assertEquals("the agent was retired", row(move.id).detail);
    assertEquals(List.of(), system.writes("purge"));
  }
}
