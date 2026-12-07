package eu.wohlben.qits.agents.service.api;

import eu.wohlben.qits.agents.service.entity.AgentClaim;
import eu.wohlben.qits.agents.service.entity.AgentMigration;
import eu.wohlben.qits.agents.service.entity.AgentTurn;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Every shape this API serves or reads, in one place, and each one registered for reflection in
 * {@link ApiWireReflection} (ApiWireReflectionTest walks this class's nested types).
 *
 * <p>The token value appears in {@link LaunchDto} and nowhere else.
 */
public final class AgentsWire {

  private AgentsWire() {}

  /** One agent as the list answers it. */
  public record AgentSummaryDto(
      String name,
      String description,
      int generation,
      String desiredState,
      String reportedState,
      Integer reportedGeneration,
      String sessionId,
      Instant reportedAt,
      String reportedDetail,
      String declarationHash,
      String tokenSubject,
      long openClaims) {

    static AgentSummaryDto of(ProjectAgent agent, long openClaims) {
      return new AgentSummaryDto(
          agent.name,
          agent.description,
          agent.generation,
          agent.desiredState.name(),
          agent.reportedState.name(),
          agent.reportedGeneration,
          agent.sessionId,
          agent.reportedAt,
          agent.reportedDetail,
          agent.declarationHash,
          agent.tokenSubject,
          openClaims);
    }
  }

  /** One agent in full: the list's fields plus its declaration's texts. */
  public record AgentDto(
      String name,
      String description,
      int generation,
      String desiredState,
      String reportedState,
      Integer reportedGeneration,
      String sessionId,
      Instant reportedAt,
      String reportedDetail,
      String declarationHash,
      String tokenSubject,
      long openClaims,
      String brief,
      String recoveryPrompt,
      String model,
      String effort,
      List<String> disabledPlugins) {

    static AgentDto of(ProjectAgent agent, long openClaims) {
      return new AgentDto(
          agent.name,
          agent.description,
          agent.generation,
          agent.desiredState.name(),
          agent.reportedState.name(),
          agent.reportedGeneration,
          agent.sessionId,
          agent.reportedAt,
          agent.reportedDetail,
          agent.declarationHash,
          agent.tokenSubject,
          openClaims,
          agent.brief,
          agent.recoveryPrompt,
          agent.model,
          agent.effort,
          plugins(agent));
    }
  }

  /**
   * A work item the agent holds, or held. {@code releasedOn} is the closed status that released it
   * (qits-2718), absent when an assignee move did.
   */
  public record ClaimDto(
      UUID entityId,
      String qualifiedId,
      String archetype,
      String title,
      String claimedBy,
      Instant claimedAt,
      Instant releasedAt,
      String releasedBy,
      String releasedOn) {

    static ClaimDto of(AgentClaim claim) {
      return new ClaimDto(
          claim.entityId,
          claim.qualifiedId,
          claim.archetype,
          claim.title,
          claim.claimedBy,
          claim.claimedAt,
          claim.releasedAt,
          claim.releasedBy,
          claim.releasedOn);
    }
  }

  /** One turn of the agent's inbox. */
  public record TurnDto(
      UUID id, int generation, String kind, String text, Instant createdAt, Instant deliveredAt) {

    static TurnDto of(AgentTurn turn) {
      return new TurnDto(
          turn.id, turn.generation, turn.kind.name(), turn.text, turn.createdAt, turn.deliveredAt);
    }
  }

  /**
   * What the runtime starts an agent with: its declaration's brief, model and the plugins it runs
   * without, the generation to run, the session to resume, and the credential — the one answer that
   * carries the token.
   */
  public record LaunchDto(
      String project,
      UUID projectId,
      String name,
      int generation,
      String brief,
      String model,
      String effort,
      String sessionId,
      String token,
      String tokenSubject,
      List<String> disabledPlugins,
      LaunchMigration migration) {

    static LaunchDto of(ProjectAgent agent, AgentMigration migration) {
      return new LaunchDto(
          agent.projectSlug,
          agent.projectId,
          agent.name,
          agent.generation,
          agent.brief,
          agent.model,
          agent.effort,
          agent.sessionId,
          agent.tokenValue,
          agent.tokenSubject,
          plugins(agent),
          migration == null ? null : LaunchMigration.of(migration));
    }
  }

  /**
   * {@code launch}'s {@code migration} (qits-3212): the agent's open move to another target — what
   * its daemon acts on (REQUESTED: check and pack; RESTORING: restore) — or null when there is none.
   */
  public record LaunchMigration(UUID id, String state, boolean force) {

    static LaunchMigration of(AgentMigration migration) {
      return new LaunchMigration(migration.id, migration.state.name(), migration.force);
    }
  }

  /**
   * {@code POST …/migration} (qits-3212): the target to move to, null for anywhere but where the
   * agent runs; {@code force} skips the busy and not-running checks and the wait for the daemon.
   * The whole body may be absent.
   */
  public record MigrationRequest(UUID targetId, Boolean force) {}

  /**
   * {@code PUT …/migration/report} (qits-3212): the daemon's answer on its open move — READY or
   * REFUSED while it is REQUESTED, RESTORED while it is RESTORING — with its check's findings and,
   * on READY, the harness session the bundle carries.
   */
  public record MigrationReport(
      UUID migrationId, String state, List<String> findings, String sessionId) {}

  /**
   * One move of an agent to another target (qits-3212). {@code hasBundle} says whether the packed
   * state is held; the bytes are served by {@code GET …/migration/bundle} alone.
   */
  public record MigrationDto(
      UUID id,
      String state,
      UUID pinTargetId,
      UUID avoidTargetId,
      UUID fromTargetId,
      boolean force,
      List<String> findings,
      String detail,
      String bundleSessionId,
      boolean hasBundle,
      String requestedBy,
      Instant requestedAt,
      Instant updatedAt) {

    static MigrationDto of(AgentMigration migration) {
      return new MigrationDto(
          migration.id,
          migration.state.name(),
          migration.pinTargetId,
          migration.avoidTargetId,
          migration.fromTargetId,
          migration.force,
          migration.findings == null ? List.of() : List.of(migration.findings),
          migration.detail,
          migration.bundleSessionId,
          migration.hasBundle,
          migration.requestedBy,
          migration.requestedAt,
          migration.updatedAt);
    }
  }

  /** The agent's disabled plugins as a list, never null. */
  private static List<String> plugins(ProjectAgent agent) {
    return agent.disabledPlugins == null ? List.of() : List.of(agent.disabledPlugins);
  }

  /**
   * {@code PUT …/report}: the generation the runtime runs, its state (STARTING, IDLE, BUSY, EXITED
   * or FAILED), and optionally the harness session and a line of detail.
   */
  public record ReportRequest(Integer generation, String state, String sessionId, String detail) {}

  /**
   * {@code POST …/usage}: a batch of the agent's transcript usage, at most 500 messages, each
   * counted once per {@code sessionId} by its {@code messageId} (qits-2521).
   */
  public record UsageReport(String sessionId, List<UsageMessage> messages) {}

  /**
   * One assistant message of the agent's transcript: the Claude model ({@code message.model}), the
   * four token counts of its {@code message.usage}, and the item its worktree names — null for the
   * overseer's own messages.
   */
  public record UsageMessage(
      String messageId,
      String workQualifiedId,
      String model,
      long inputTokens,
      long outputTokens,
      long cacheCreationTokens,
      long cacheReadTokens,
      Instant at) {}

  /** {@code GET /me}: which agent the caller's credential is. */
  public record MeDto(String project, UUID projectId, String name, int generation) {

    static MeDto of(ProjectAgent agent) {
      return new MeDto(agent.projectSlug, agent.projectId, agent.name, agent.generation);
    }
  }

  /** Every refusal's body. */
  public record ErrorBody(String error) {}
}
