package eu.wohlben.qits.agents.service.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.quarkus.runtime.annotations.RegisterForReflection;
import java.time.Instant;
import java.util.UUID;

/**
 * <b>Consumed, not published</b>: this service's copy of qits-workspaces' {@code
 * ProjectAgentWaitNotice} (qits-3651), read off the durable consumption {@code
 * agents-wait-notices} ({@code bus/WaitNoticeListener}) and applied by {@code
 * control/WaitNotices}. A project agent's declared wait is still OPEN, and something happened to
 * its subject that the agent should hear without the wait ending: today only {@link #JOINED},
 * another branch added to the release request the wait waits on. qits-workspaces announces each
 * wait and joined branch once.
 *
 * <p>Bound by name and lenient to fields this copy does not know. It is deliberately not a {@code
 * QitsEvent}: nothing here publishes it.
 *
 * @param agentSubject the holder's token principal (e.g. {@code
 *     tok-project-agent-qits-developer})
 * @param workId the item the wait is held for
 * @param workQualifiedId the item's qualified id
 * @param label the holder's own text
 * @param kind what happened; {@link #JOINED}
 * @param branch the branch that joined
 * @param repository the repository it joined in
 * @param releaseRequestId the request's uuid
 * @param releaseRequestQualifiedId the request's qualified id, e.g. {@code qits-ci-service-rr-12}
 * @param matchedEventId the BranchDeliveryChanged that said so
 */
@RegisterForReflection
@JsonIgnoreProperties(ignoreUnknown = true)
public record ProjectAgentWaitNotice(
    UUID eventId,
    UUID waitId,
    String projectId,
    String agentSubject,
    String workId,
    String workQualifiedId,
    String label,
    String kind,
    String branch,
    String repository,
    String releaseRequestId,
    String releaseRequestQualifiedId,
    String matchedEventId,
    Instant occurredAt) {

  /** Another branch joined the release request the wait waits on. */
  public static final String JOINED = "JOINED";
}
