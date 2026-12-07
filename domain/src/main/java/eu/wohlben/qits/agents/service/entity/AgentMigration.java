package eu.wohlben.qits.agents.service.entity;

import eu.wohlben.qits.eventstream.Uncaused;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Basic;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.Formula;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One move of an agent to another execution target ({@code agent_migration}, qits-3212): who asked,
 * where to, how far it got ({@link MigrationState}), what the daemon's check found and the state it
 * packed. Read and written only through {@code control/Migrations}; at most one open row per agent
 * ({@code agent_migration_open_uq}). Never deleted.
 *
 * <p>{@link #bundle} is up to {@code qits.agents.migration.bundle-max-bytes} (64 MiB) and LAZY, so
 * no read but the bundle door's loads it; {@link #hasBundle} answers whether one is held without
 * reading it. It is cleared when the move is DONE.
 *
 * <p><b>Uncaused.</b> An operator's request starts a move (its caller is {@code requested_by} and on
 * the door's log line); every later step is the runtime's sweep or the agent's own daemon.
 */
@Entity
@Table(name = "agent_migration")
@Uncaused
public class AgentMigration extends PanacheEntityBase {

  @Id public UUID id;

  @Column(name = "agent_id", nullable = false)
  public UUID agentId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 16)
  public MigrationState state;

  /** The target the operator named, or null: then {@link #avoidTargetId} applies. */
  @Column(name = "pin_target_id")
  public UUID pinTargetId;

  /** The target to avoid when none was named: the one the agent's lease ran on, or null. */
  @Column(name = "avoid_target_id")
  public UUID avoidTargetId;

  /** The target the agent's lease ran on when the move was asked for, or null. */
  @Column(name = "from_target_id")
  public UUID fromTargetId;

  /** Skips the busy and not-running checks, and the wait for the daemon's answer. */
  @Column(nullable = false)
  public boolean force;

  /** What the daemon's check reported; empty when it named nothing. */
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(nullable = false, columnDefinition = "text[]")
  public String[] findings = new String[0];

  /** Why the move FAILED, or the last step's note; null when there is none. */
  @Column(columnDefinition = "text")
  public String detail;

  /** The packed state the daemon uploaded; LAZY: only the bundle door reads it. */
  @Basic(fetch = FetchType.LAZY)
  @Column(columnDefinition = "bytea")
  public byte[] bundle;

  /** Whether {@link #bundle} holds anything, without loading it. */
  @Formula("(bundle is not null)")
  public boolean hasBundle;

  /** The harness session the bundle carries, as the daemon's READY named it. */
  @Column(name = "bundle_session_id", length = 128)
  public String bundleSessionId;

  @Column(name = "requested_by", nullable = false, length = 256)
  public String requestedBy;

  @Column(name = "requested_at", nullable = false)
  public Instant requestedAt;

  @Column(name = "updated_at", nullable = false)
  public Instant updatedAt;
}
