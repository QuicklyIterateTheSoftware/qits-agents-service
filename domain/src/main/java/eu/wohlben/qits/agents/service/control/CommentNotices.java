package eu.wohlben.qits.agents.service.control;

import eu.wohlben.qits.agents.service.entity.AgentClaim;
import eu.wohlben.qits.agents.service.entity.DesiredState;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import eu.wohlben.qits.agents.service.entity.TurnKind;
import eu.wohlben.qits.agents.service.events.EntityCommented;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * <b>COMMENTED turns from qits-projects' {@code EntityCommented}</b> (design decision 5): a comment
 * anywhere under an item an agent holds open — its {@code rootEntityId}, the epic of a task or a
 * feature, else the item itself — tells that agent, unless the agent wrote it ({@code changedBy} is
 * its token subject). The text is qits-projects' {@code CommentTurns.text} format with the claim's
 * qualified id: {@code (<who> just commented on <qualifiedId>)}, where {@code who} is {@code
 * authorAgentOf + "'s agent"} for an agent's comment, else the author's name, else the principal.
 *
 * <p><b>A mention reaches an agent anywhere in its project</b> (qits-3022): an {@code @<name>} in
 * the body ({@code mentions}) of a comment on any item of the agent's project tells the RUNNING
 * agent of that project with that roster name the same line, naming the item commented on — the
 * event's {@code qualifiedId}, else {@code <projectSlug>-<number>}. An agent that holds the item's
 * root already heard of the comment and hears nothing more; {@code @desk} names no roster agent
 * and stays the desk's (qits-1660).
 *
 * <p><b>A comment on an item a held item needs reaches its holder</b> (qits-3023): an agent with
 * an open claim on a root in the event's {@code neededBy}, that did not hear of the comment already,
 * reads {@code (<who> just commented on <item>, which <held> needs)} ({@link
 * NeedNotices#heldNeeding}).
 *
 * <p>A RETIRED agent's claims stay for the record but hear nothing. A redelivered event queues
 * nothing twice ({@code agent_turn_source_uq}, checked by a read first).
 */
@ApplicationScoped
public class CommentNotices {

  private static final Logger LOG = Logger.getLogger(CommentNotices.class);

  @Inject Agents agents;

  /** Applies one comment. A payload that names no usable item is logged and ignored. */
  // Its own transaction on the agents datasource, never the listener's: qits-eventstream runs a
  // durable listener inside its claiming transaction on the eventstream outbox, and joining that
  // from a second non-XA datasource fails every event ("Exception in association of connection to
  // existing transaction", 2026.1124.52642). A redelivery after a failed claim commit is harmless:
  // the open-claim check and agent_turn_source_uq make the effect idempotent.
  @Transactional(Transactional.TxType.REQUIRES_NEW)
  public void commented(EntityCommented event) {
    String root = event.rootEntityId() != null ? event.rootEntityId() : event.entityId();
    UUID rootId = Assignments.Ids.uuid(root);
    if (rootId == null) {
      LOG.warnf("EntityCommented %s names no item (%s); nobody to tell", event.eventId(), root);
      return;
    }
    Set<UUID> told = new HashSet<>();
    List<AgentClaim> open = AgentClaim.list("entityId = ?1 and releasedAt is null", rootId);
    for (AgentClaim claim : open) {
      ProjectAgent agent = agents.byId(claim.agentId).orElse(null);
      if (tell(agent, event, claim.qualifiedId)) {
        told.add(agent.id);
      }
    }
    for (ProjectAgent agent : mentioned(event)) {
      if (!told.contains(agent.id) && tell(agent, event, itemId(event, agent))) {
        told.add(agent.id);
      }
    }
    // The agents whose held items need the item commented on (qits-3023).
    UUID itemId = Assignments.Ids.uuid(event.entityId());
    if (itemId == null) {
      return;
    }
    for (Map.Entry<UUID, List<String>> held :
        NeedNotices.heldNeeding(itemId, event.neededBy()).entrySet()) {
      ProjectAgent agent = agents.byId(held.getKey()).orElse(null);
      if (agent != null && !told.contains(agent.id)) {
        tell(
            agent,
            event,
            itemId(event, agent) + ", " + NeedNotices.which(held.getValue()));
      }
    }
  }

  /** Queues the line for a RUNNING agent that did not write the comment; whether it did. */
  private static boolean tell(ProjectAgent agent, EntityCommented event, String qualifiedId) {
    if (agent == null || agent.desiredState != DesiredState.RUNNING) {
      return false;
    }
    if (event.changedBy() != null && event.changedBy().equals(agent.tokenSubject)) {
      return false;
    }
    Assignments.Turns.queue(
        agent,
        TurnKind.COMMENTED,
        "(" + who(event) + " just commented on " + qualifiedId + ")",
        event.eventId());
    return true;
  }

  /** The agents of the comment's project its body names, in the order it names them. */
  List<ProjectAgent> mentioned(EntityCommented event) {
    if (event.mentions() == null || event.mentions().isEmpty()) {
      return List.of();
    }
    if (event.projectId() == null || event.projectId().isBlank()) {
      return List.of();
    }
    // The project's UUID or its slug (qits-3078): its agents by either.
    List<ProjectAgent> ofProject = agents.ofProject(event.projectId());
    return event.mentions().stream()
        .flatMap(
            name ->
                ofProject.stream()
                    .filter(a -> a.name != null && a.name.toLowerCase(Locale.ROOT).equals(name)))
        .distinct()
        .toList();
  }

  /** The item commented on, by its qualified id. */
  static String itemId(EntityCommented event, ProjectAgent agent) {
    if (present(event.qualifiedId())) {
      return event.qualifiedId();
    }
    return agent.projectSlug + "-" + event.number();
  }

  /** Who the comment is by, as a person reads it. */
  static String who(EntityCommented event) {
    if (present(event.authorAgentOf())) {
      return event.authorAgentOf() + "'s agent";
    }
    if (present(event.authorName())) {
      return event.authorName();
    }
    return event.author();
  }

  private static boolean present(String value) {
    return value != null && !value.isBlank();
  }
}
