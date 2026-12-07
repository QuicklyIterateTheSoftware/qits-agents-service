package eu.wohlben.qits.agents.service.control;

import eu.wohlben.qits.agents.service.entity.AgentMigration;
import eu.wohlben.qits.agents.service.entity.DesiredState;
import eu.wohlben.qits.agents.service.entity.MigrationState;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import eu.wohlben.qits.id.Ids;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.LockModeType;
import jakarta.transaction.Transactional;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * <b>An agent's moves to another execution target, read and written in one place</b> (qits-3212):
 * the doors ({@code api/MigrationResource}) and the runtime's {@code runtime/AgentMigrations} go
 * through this class and nothing else touches {@code agent_migration}. Each write is its own
 * transaction. A write the daemon must hear of at once — a move asked for, refused, failed or done
 * — publishes {@code ProjectAgentChanged} through {@link Agents#migrationChanged}, which is still
 * {@code Agents}' one publisher, in the same transaction.
 *
 * <p>A refusal is a 409 whose text starts with its code, {@code CODE: why} ({@link
 * AgentsException#conflict(String, String)}).
 */
@ApplicationScoped
public class Migrations {

  private static final Logger LOG = Logger.getLogger(Migrations.class);

  /** The agent is RETIRED: there is nothing to move. */
  public static final String AGENT_RETIRED = "AGENT_RETIRED";

  /** The agent already has an open move. */
  public static final String MIGRATION_IN_PROGRESS = "MIGRATION_IN_PROGRESS";

  /** The named target is the one the agent's RUNNING lease runs on. */
  public static final String ALREADY_THERE = "ALREADY_THERE";

  /** The agent reports BUSY (unless forced). */
  public static final String AGENT_BUSY = "AGENT_BUSY";

  /** No lease, or one that is not RUNNING: no daemon to check and pack (unless forced). */
  public static final String AGENT_NOT_RUNNING = "AGENT_NOT_RUNNING";

  /** A report or bundle names no open move of the agent's. */
  public static final String NO_OPEN_MIGRATION = "NO_OPEN_MIGRATION";

  /** A report or bundle that does not fit the open move's state. */
  public static final String MIGRATION_STATE_MISMATCH = "MIGRATION_STATE_MISMATCH";

  /** What the daemon reports on a move. */
  public enum Report {
    /** Checked and packed (REQUESTED → PACKED). */
    READY,
    /** The check refused the move (REQUESTED → REFUSED, final). */
    REFUSED,
    /** The bundle is restored in the new container (RESTORING → DONE, final). */
    RESTORED
  }

  @Inject Agents agents;

  // --- reads -----------------------------------------------------------------------------------

  /** The agent's open move (REQUESTED, PACKED, MOVING or RESTORING), if any. */
  @Transactional
  public Optional<AgentMigration> open(UUID agentId) {
    return AgentMigration.find(
            "agentId = ?1 and state in ?2", agentId, openStates())
        .firstResultOptional();
  }

  /** The agent's newest move by {@code requested_at}, open or final. */
  @Transactional
  public Optional<AgentMigration> newest(UUID agentId) {
    return AgentMigration.find("agentId = ?1 order by requestedAt desc, id desc", agentId)
        .firstResultOptional();
  }

  /** Every open move, oldest first: what the runtime's sweep steps. */
  @Transactional
  public List<AgentMigration> open() {
    return AgentMigration.list("state in ?1 order by requestedAt, id", openStates());
  }

  @Transactional
  public Optional<AgentMigration> byId(UUID id) {
    return AgentMigration.findByIdOptional(id);
  }

  /** The bundle of the agent's open move; empty when there is no open move or it holds none. */
  @Transactional
  public Optional<byte[]> bundle(UUID agentId) {
    return open(agentId).filter(m -> m.hasBundle).map(m -> m.bundle);
  }

  // --- the door's writes -----------------------------------------------------------------------

  /**
   * Opens a move of the agent, REQUESTED, and publishes {@code ProjectAgentChanged} so the daemon
   * reads {@code launch} at once. The agent's row is locked for the check, so two requests never
   * both open one.
   *
   * @throws AgentsException 404 no such agent; 409 {@link #AGENT_RETIRED}, {@link
   *     #MIGRATION_IN_PROGRESS}
   */
  @Transactional
  public AgentMigration request(
      UUID agentId,
      UUID pinTargetId,
      UUID avoidTargetId,
      UUID fromTargetId,
      boolean force,
      String requestedBy) {
    ProjectAgent agent = ProjectAgent.findById(agentId, LockModeType.PESSIMISTIC_WRITE);
    if (agent == null) {
      throw AgentsException.notFound("no such agent");
    }
    if (agent.desiredState == DesiredState.RETIRED) {
      throw AgentsException.conflict(AGENT_RETIRED, "agent " + agent.name + " is RETIRED");
    }
    if (open(agentId).isPresent()) {
      throw AgentsException.conflict(
          MIGRATION_IN_PROGRESS, "agent " + agent.name + " is already being moved");
    }
    Instant now = now();
    AgentMigration migration = new AgentMigration();
    migration.id = Ids.newId();
    migration.agentId = agentId;
    migration.state = MigrationState.REQUESTED;
    migration.pinTargetId = pinTargetId;
    migration.avoidTargetId = avoidTargetId;
    migration.fromTargetId = fromTargetId;
    migration.force = force;
    migration.requestedBy = requestedBy;
    migration.requestedAt = now;
    migration.updatedAt = now;
    migration.persist();
    LOG.infof(
        "agent %s/%s: move %s requested by %s (pin %s, avoid %s, from %s%s)",
        agent.projectSlug,
        agent.name,
        migration.id,
        requestedBy,
        pinTargetId,
        avoidTargetId,
        fromTargetId,
        force ? ", forced" : "");
    agents.migrationChanged(agent);
    return migration;
  }

  // --- the daemon's writes ---------------------------------------------------------------------

  /**
   * The daemon's answer on the agent's open move {@code migrationId}: READY and REFUSED at
   * REQUESTED, RESTORED at RESTORING. READY moves it to PACKED and keeps {@code sessionId} as the
   * bundle's session when a bundle is held; REFUSED ends it REFUSED; RESTORED ends it DONE and drops
   * the bundle. {@code findings}, when given, replace the row's. REFUSED and RESTORED publish.
   *
   * @throws AgentsException 409 {@link #NO_OPEN_MIGRATION}, {@link #MIGRATION_STATE_MISMATCH}
   */
  @Transactional
  public AgentMigration report(
      UUID agentId, UUID migrationId, Report report, List<String> findings, String sessionId) {
    AgentMigration migration = open(agentId).orElse(null);
    if (migration == null || !migration.id.equals(migrationId)) {
      throw AgentsException.conflict(
          NO_OPEN_MIGRATION, "move " + migrationId + " is not this agent's open move");
    }
    MigrationState expected =
        report == Report.RESTORED ? MigrationState.RESTORING : MigrationState.REQUESTED;
    if (migration.state != expected) {
      throw AgentsException.conflict(
          MIGRATION_STATE_MISMATCH,
          report + " fits a " + expected + " move, and move " + migrationId + " is "
              + migration.state);
    }
    if (findings != null) {
      migration.findings =
          findings.stream().filter(Objects::nonNull).toArray(String[]::new);
    }
    migration.updatedAt = now();
    switch (report) {
      case READY -> {
        migration.state = MigrationState.PACKED;
        if (sessionId != null && !sessionId.isBlank() && migration.hasBundle) {
          migration.bundleSessionId = sessionId;
        }
      }
      case REFUSED -> migration.state = MigrationState.REFUSED;
      case RESTORED -> {
        migration.state = MigrationState.DONE;
        migration.bundle = null;
        migration.hasBundle = false;
      }
    }
    LOG.infof("move %s of agent %s: the daemon reported %s, now %s", migration.id, agentId, report, migration.state);
    if (migration.state.isFinal()) {
      agents.byId(agentId).ifPresent(agents::migrationChanged);
    }
    return migration;
  }

  /**
   * Stores the packed state on the agent's open move, which must be REQUESTED; a second upload
   * replaces the first.
   *
   * @throws AgentsException 409 {@link #NO_OPEN_MIGRATION}, {@link #MIGRATION_STATE_MISMATCH}
   */
  @Transactional
  public void storeBundle(UUID agentId, byte[] bundle) {
    AgentMigration migration =
        open(agentId)
            .orElseThrow(
                () -> AgentsException.conflict(NO_OPEN_MIGRATION, "this agent has no open move"));
    if (migration.state != MigrationState.REQUESTED) {
      throw AgentsException.conflict(
          MIGRATION_STATE_MISMATCH,
          "a bundle is taken while the move is REQUESTED, and move " + migration.id + " is "
              + migration.state);
    }
    migration.bundle = bundle;
    migration.updatedAt = now();
    LOG.infof("move %s of agent %s: a bundle of %d bytes stored", migration.id, agentId, bundle.length);
  }

  // --- the runtime's writes --------------------------------------------------------------------

  /**
   * Moves the move {@code migrationId} from {@code from} to {@code to} — only while it is still at
   * {@code from}, so a step repeated after a crash, or raced by the daemon's report, writes
   * nothing. {@code detail}, when given, is kept. A final {@code to} publishes. Answers whether it
   * moved.
   */
  @Transactional
  public boolean move(UUID migrationId, MigrationState from, MigrationState to, String detail) {
    AgentMigration migration = AgentMigration.findById(migrationId);
    if (migration == null || migration.state != from) {
      return false;
    }
    migration.state = to;
    if (detail != null) {
      migration.detail = detail;
    }
    migration.updatedAt = now();
    LOG.infof(
        "move %s of agent %s: %s -> %s%s",
        migrationId, migration.agentId, from, to, detail == null ? "" : " (" + detail + ")");
    if (to.isFinal()) {
      agents.byId(migration.agentId).ifPresent(agents::migrationChanged);
    }
    return true;
  }

  // --- internals -------------------------------------------------------------------------------

  private static List<MigrationState> openStates() {
    return List.of(
        MigrationState.REQUESTED,
        MigrationState.PACKED,
        MigrationState.MOVING,
        MigrationState.RESTORING);
  }

  /** Microseconds, as postgres stores them, so a read-back equals what was written. */
  private static Instant now() {
    return Instant.now().truncatedTo(ChronoUnit.MICROS);
  }
}
