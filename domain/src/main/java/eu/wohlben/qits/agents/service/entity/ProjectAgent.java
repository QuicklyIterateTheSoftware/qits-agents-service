package eu.wohlben.qits.agents.service.entity;

import eu.wohlben.qits.eventstream.Uncaused;
import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * One declared agent of a project's roster file, {@code agents/<project>.yml} ({@code agent}): what
 * its entry says, which generation of it should run, what the runtime last reported, and its
 * credential.
 *
 * <p>{@code generation} is 1 at first sight and moves by one exactly when the entry's hash ({@code
 * AgentRosterDocument.hash}, the SHA-256 of its canonical JSON) changes, or when a RETIRED agent is declared again. A row is
 * never deleted: an agent its roster no longer declares is RETIRED, its token revoked, and its
 * claims and turns stay for the record.
 *
 * <p>{@code token_value} is the commissioned bearer, handed to the runtime by {@code launch} and
 * never served by any other door.
 *
 * <p><b>Uncaused.</b> The roster reconcile writes the declaration (its cause is a release of this
 * service, which carries the roster files), and the runtime writes the report (its caller is on the door's log line).
 */
@Entity
@Table(name = "agent")
@Uncaused
public class ProjectAgent extends PanacheEntityBase {

  @Id public UUID id;

  @Column(name = "project_id", nullable = false)
  public UUID projectId;

  @Column(name = "project_slug", nullable = false, length = 63)
  public String projectSlug;

  @Column(nullable = false, length = 32)
  public String name;

  @Column(nullable = false, columnDefinition = "text")
  public String description;

  @Column(nullable = false, columnDefinition = "text")
  public String brief;

  @Column(name = "recovery_prompt", nullable = false, columnDefinition = "text")
  public String recoveryPrompt;

  @Column(length = 64)
  public String model;

  @Column(length = 32)
  public String effort;

  /**
   * The Claude Code plugins the declaration says the agent runs without (qits-2967), sorted; empty
   * when it names none. Served on {@code launch}.
   */
  @JdbcTypeCode(SqlTypes.ARRAY)
  @Column(name = "disabled_plugins", nullable = false, columnDefinition = "text[]")
  public String[] disabledPlugins = new String[0];

  @Column(name = "declaration_hash", nullable = false, columnDefinition = "char(64)")
  public String declarationHash;

  @Column(nullable = false)
  public int generation;

  @Enumerated(EnumType.STRING)
  @Column(name = "desired_state", nullable = false, length = 16)
  public DesiredState desiredState;

  @Enumerated(EnumType.STRING)
  @Column(name = "reported_state", nullable = false, length = 16)
  public ReportedState reportedState;

  @Column(name = "reported_generation")
  public Integer reportedGeneration;

  @Column(name = "session_id", length = 128)
  public String sessionId;

  @Column(name = "reported_detail", columnDefinition = "text")
  public String reportedDetail;

  @Column(name = "reported_at")
  public Instant reportedAt;

  @Column(name = "token_id")
  public UUID tokenId;

  @Column(name = "token_subject", length = 128)
  public String tokenSubject;

  @Column(name = "token_value", columnDefinition = "text")
  public String tokenValue;

  /**
   * The qits-system AGENT lease the runtime last asked for (qits-2519), null when there is none.
   * Written only by the runtime, through {@code Agents.storeLease} and {@code Agents.clearLease}.
   */
  @Column(name = "lease_id")
  public UUID leaseId;

  /**
   * The platform CA's anchor bundle (PEM) held when {@link #leaseId}'s lease was asked for
   * (qits-2636), or null when none was held then. Written by {@code Agents.storeLease}, at the
   * same moment as {@link #leaseId}, and — only while it is null — by {@code
   * Agents.storeTrustAnchors}, which gives a live lease asked for without one today's bundle
   * (qits-2525). Never touched by a roll ({@code AgentSpecRoll}), which reads it back unchanged.
   * That is what keeps a CA rotation alone from moving the composed spec's hash and rolling a
   * running container: a held bundle is replaced only at this agent's next lease.
   */
  @Column(name = "trust_anchors", columnDefinition = "text")
  public String trustAnchors;

  @Column(name = "created_at", nullable = false)
  public Instant createdAt;

  @Column(name = "updated_at", nullable = false)
  public Instant updatedAt;
}
