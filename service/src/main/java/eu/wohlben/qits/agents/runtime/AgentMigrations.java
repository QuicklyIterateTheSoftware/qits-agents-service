package eu.wohlben.qits.agents.runtime;

import eu.wohlben.qits.agents.runtime.AgentLeases.Placement;
import eu.wohlben.qits.agents.runtime.SystemLeasesApi.Lease;
import eu.wohlben.qits.agents.runtime.SystemLeasesApi.LeaseState;
import eu.wohlben.qits.agents.runtime.SystemLeasesClient.LeaseRefused;
import eu.wohlben.qits.agents.service.control.Agents;
import eu.wohlben.qits.agents.service.control.AgentsException;
import eu.wohlben.qits.agents.service.control.Migrations;
import eu.wohlben.qits.agents.service.entity.AgentMigration;
import eu.wohlben.qits.agents.service.entity.DesiredState;
import eu.wohlben.qits.agents.service.entity.MigrationState;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import eu.wohlben.qits.agents.service.entity.ReportedState;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * <b>An agent's move to another execution target</b> (qits-3212). qits-system places an AGENT lease
 * on the target that holds its work volume, so moving an agent is: its daemon checks and packs the
 * agent's state, the lease is ended, the work volume purged, and a new lease asked for pinned to the
 * named target (or avoiding the one it ran on), where the daemon restores the bundle.
 *
 * <p>{@link #request} is the operator's door ({@code POST …/migration}); {@link #step} is driven by
 * {@link AgentLeaseSweep#sweep} and takes each open move ({@code control/Migrations}) one step:
 *
 * <ul>
 *   <li><b>REQUESTED</b>: waits for the daemon's READY or REFUSED. With no answer within {@code
 *       qits.agents.migration.pack-timeout} (5 minutes) of the request the move FAILS ({@code the
 *       daemon did not answer}) — or, forced, goes on as PACKED with whatever bundle it holds. A
 *       forced move of an agent with no RUNNING lease is PACKED at once.
 *   <li><b>PACKED</b>: the lease is ended ({@code DELETE /leases/{id}}) and read on following
 *       sweeps until it is ENDED or gone, then forgotten; then the work volume {@code agent-<id>} is
 *       purged ({@code DELETE /work-volumes/{workKey}}; 404 is as good, 409 {@code
 *       WORK_VOLUME_IN_USE} is asked again next sweep) → MOVING.
 *   <li><b>MOVING</b>: the new lease is asked for through {@link AgentLeases#apply(ProjectAgent,
 *       Placement)} — the usual spec, trust anchors and {@code LEASE_EXISTS} adoption, placed by the
 *       move's {@code pinTargetId}/{@code avoidTargetId} → RESTORING. It may sit QUEUED while the
 *       purge runs; that is expected.
 *   <li><b>RESTORING</b>: the ordinary runtime resumes (a failed container is re-leased, placed the
 *       same way); the move ends DONE when the daemon reports RESTORED. No timeout.
 * </ul>
 *
 * <p>While a move is REQUESTED, PACKED or MOVING it owns the agent's lease: {@link #step} answers
 * those agents and the sweep neither asks, observes, re-asks nor rolls for them. A RETIRED agent's
 * open move FAILS. Every step is restart-safe: the state lives in the row, each outbound call is
 * idempotent, and the row moves only from the state it was read in ({@code Migrations#move}). Every
 * HTTP call is made outside any transaction; a refusal never throws out of {@link #step}.
 */
@ApplicationScoped
public class AgentMigrations {

  private static final Logger LOG = Logger.getLogger(AgentMigrations.class);

  static final String DAEMON_SILENT = "the daemon did not answer";

  @Inject Agents agents;

  @Inject Migrations migrations;

  @Inject AgentLeases leases;

  @Inject SystemLeasesClient system;

  @ConfigProperty(name = "qits.agents.migration.pack-timeout", defaultValue = "PT5M")
  Duration packTimeout;

  // --- the door ----------------------------------------------------------------------------------

  /**
   * Opens a move of {@code agent} to {@code targetId} (null: anywhere but where it runs). The lease
   * is read to learn where the agent runs: that target is the move's {@code fromTargetId}, and its
   * {@code avoidTargetId} when no target is named.
   *
   * @throws AgentsException 409 {@code AGENT_RETIRED}, {@code MIGRATION_IN_PROGRESS}, {@code
   *     ALREADY_THERE}, and unless {@code force} {@code AGENT_BUSY} and {@code AGENT_NOT_RUNNING};
   *     503 when qits-system could not be asked for the lease
   */
  public AgentMigration request(
      ProjectAgent agent, UUID targetId, boolean force, String requestedBy) {
    if (agent.desiredState == DesiredState.RETIRED) {
      throw AgentsException.conflict(
          Migrations.AGENT_RETIRED, "agent " + agent.name + " is RETIRED");
    }
    if (migrations.open(agent.id).isPresent()) {
      throw AgentsException.conflict(
          Migrations.MIGRATION_IN_PROGRESS, "agent " + agent.name + " is already being moved");
    }
    Optional<Lease> lease = Optional.empty();
    if (agent.leaseId != null) {
      try {
        lease = system.get(agent.leaseId);
      } catch (LeaseRefused refused) {
        throw AgentsException.unavailable(
            "qits-system could not be asked where agent " + agent.name + " runs: "
                + refused.getMessage());
      }
    }
    UUID current = lease.map(Lease::targetId).orElse(null);
    boolean running = lease.map(l -> l.leaseState() == LeaseState.RUNNING).orElse(false);
    if (targetId != null && running && targetId.equals(current)) {
      throw AgentsException.conflict(
          Migrations.ALREADY_THERE, "agent " + agent.name + " already runs on target " + targetId);
    }
    if (!force && agent.reportedState == ReportedState.BUSY) {
      throw AgentsException.conflict(
          Migrations.AGENT_BUSY,
          "agent " + agent.name + " is BUSY; wait for it to be IDLE, or force the move");
    }
    if (!force && !running) {
      throw AgentsException.conflict(
          Migrations.AGENT_NOT_RUNNING,
          "agent " + agent.name + " has no RUNNING lease, so no daemon to check and pack its"
              + " state; force the move to go without");
    }
    return migrations.request(
        agent.id, targetId, targetId == null ? current : null, current, force, requestedBy);
  }

  // --- the sweep ---------------------------------------------------------------------------------

  /**
   * Takes every open move one step; answers the agents whose lease a move holds after it
   * (REQUESTED, PACKED, MOVING), which the sweep then leaves alone.
   */
  public Set<UUID> step() {
    Set<UUID> holding = new HashSet<>();
    for (AgentMigration migration : migrations.open()) {
      try {
        step(migration);
      } catch (RuntimeException e) {
        LOG.warnf(e, "Could not take move %s of agent %s a step", migration.id, migration.agentId);
      }
      migrations
          .byId(migration.id)
          .filter(m -> m.state.holdsTheLease())
          .ifPresent(m -> holding.add(m.agentId));
    }
    return holding;
  }

  /** One step of one open move; answers whether its row moved. */
  boolean step(AgentMigration migration) {
    ProjectAgent agent = agents.byId(migration.agentId).orElse(null);
    if (agent == null) {
      return false;
    }
    if (agent.desiredState == DesiredState.RETIRED) {
      return migrations.move(
          migration.id, migration.state, MigrationState.FAILED, "the agent was retired");
    }
    return switch (migration.state) {
      case REQUESTED -> requested(migration, agent);
      case PACKED -> packed(migration, agent);
      case MOVING -> moving(migration, agent);
      default -> false;
    };
  }

  /** Waits for the daemon; see the class javadoc. */
  private boolean requested(AgentMigration migration, ProjectAgent agent) {
    boolean running = false;
    if (agent.leaseId != null) {
      try {
        running =
            system.get(agent.leaseId).map(l -> l.leaseState() == LeaseState.RUNNING).orElse(false);
      } catch (LeaseRefused refused) {
        LOG.debugf(
            "Could not read lease %s of agent %s/%s being moved: %s",
            agent.leaseId, agent.projectSlug, agent.name, refused.getMessage());
        return false;
      }
    }
    if (!running && migration.force) {
      return migrations.move(
          migration.id,
          MigrationState.REQUESTED,
          MigrationState.PACKED,
          "forced: no RUNNING lease, so nothing was checked or packed");
    }
    if (Instant.now().isBefore(migration.requestedAt.plus(packTimeout))) {
      return false;
    }
    if (migration.force) {
      return migrations.move(
          migration.id,
          MigrationState.REQUESTED,
          MigrationState.PACKED,
          "forced: " + DAEMON_SILENT + "; moving "
              + (migration.hasBundle ? "with the bundle it uploaded" : "without a bundle"));
    }
    return migrations.move(
        migration.id, MigrationState.REQUESTED, MigrationState.FAILED, DAEMON_SILENT);
  }

  /** Ends the lease, then purges the work volume; see the class javadoc. */
  private boolean packed(AgentMigration migration, ProjectAgent agent) {
    if (agent.leaseId != null && !leaseGone(agent)) {
      return false;
    }
    String workKey = SystemLeasesClient.workKey(agent.id);
    try {
      var purge = system.purgeWorkVolume(workKey);
      LOG.infof(
          "agent %s/%s being moved: work volume %s %s",
          agent.projectSlug,
          agent.name,
          workKey,
          purge.map(p -> "purge asked for on target " + p.targetId()).orElse("is already gone"));
    } catch (LeaseRefused refused) {
      if (SystemLeasesClient.WORK_VOLUME_IN_USE.equals(refused.code())) {
        LOG.infof(
            "agent %s/%s being moved: work volume %s is still in use; the next sweep asks again",
            agent.projectSlug, agent.name, workKey);
      } else {
        LOG.warnf(
            "Could not purge work volume %s of agent %s/%s being moved; the next sweep asks again: %s",
            workKey, agent.projectSlug, agent.name, refused.getMessage());
      }
      return false;
    }
    return migrations.move(migration.id, MigrationState.PACKED, MigrationState.MOVING, null);
  }

  /**
   * One step of ending the agent's lease: ENDED or gone is forgotten (true); ENDING waits for the
   * next sweep; anything else is ended now, and forgotten when the answer is ENDED.
   */
  private boolean leaseGone(ProjectAgent agent) {
    UUID leaseId = agent.leaseId;
    try {
      Optional<Lease> read = system.get(leaseId);
      LeaseState state = read.map(Lease::leaseState).orElse(LeaseState.ENDED);
      if (state == LeaseState.ENDING) {
        return false;
      }
      if (state != LeaseState.ENDED) {
        LOG.infof(
            "agent %s/%s being moved: ending its AGENT lease %s (%s)",
            agent.projectSlug, agent.name, leaseId, state);
        state = system.end(leaseId).map(Lease::leaseState).orElse(LeaseState.ENDED);
        if (state != LeaseState.ENDED) {
          return false;
        }
      }
    } catch (LeaseRefused refused) {
      LOG.warnf(
          "Could not end lease %s of agent %s/%s being moved; the next sweep asks again: %s",
          leaseId, agent.projectSlug, agent.name, refused.getMessage());
      return false;
    }
    agents.clearLease(agent.id, leaseId);
    agent.leaseId = null;
    return true;
  }

  /** Asks for the new lease, placed; see the class javadoc. */
  private boolean moving(AgentMigration migration, ProjectAgent agent) {
    if (agent.leaseId == null && leases.apply(agent, Placement.of(migration)).isEmpty()) {
      return false;
    }
    return migrations.move(migration.id, MigrationState.MOVING, MigrationState.RESTORING, null);
  }
}
