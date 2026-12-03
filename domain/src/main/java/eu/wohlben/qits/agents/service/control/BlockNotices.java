package eu.wohlben.qits.agents.service.control;

import eu.wohlben.qits.agents.service.entity.AgentClaim;
import eu.wohlben.qits.agents.service.entity.DesiredState;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import eu.wohlben.qits.agents.service.entity.TurnKind;
import eu.wohlben.qits.agents.service.events.EntityBlockChanged;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * <b>BLOCK turns from qits-projects' {@code EntityBlockChanged}</b> (qits-3085): a block or unblock
 * of an item tells the agents waiting on it, which the event names itself — {@code neededBy}, the
 * roots of the items whose needs name it, and {@code createdBy}, who filed it.
 *
 * <ul>
 *   <li>An agent with an open claim on a {@code neededBy} root reads {@code (<item>, which <held>
 *       needs, was blocked by <who>: <reason>)} — several held items joined by "and".
 *   <li>Otherwise the agent of the event's project whose token subject is {@code createdBy} reads
 *       {@code (<item>, which you filed, was blocked by <who>: <reason>)}.
 * </ul>
 *
 * <p>{@code unblocked} for an unblock, and {@code : <reason>} left out when none was stated. Nobody
 * is told of their own change; an agent holding the changed item itself hears nothing here, since
 * the block door's {@code Blocked:}/{@code Unblocked:} comment already reaches it ({@link
 * CommentNotices}); a RETIRED agent hears nothing. One turn per agent and event: a redelivery queues
 * nothing twice ({@code agent_turn_source_uq}, checked by a read first). An event from a producer
 * before qits-3085 carries neither field and tells nobody.
 */
@ApplicationScoped
public class BlockNotices {

  private static final Logger LOG = Logger.getLogger(BlockNotices.class);

  @Inject Agents agents;

  /** Applies one block change. */
  // Its own transaction on the agents datasource, never the listener's — see CommentNotices.
  @Transactional(Transactional.TxType.REQUIRES_NEW)
  public void blockChanged(EntityBlockChanged event) {
    UUID itemId = Assignments.Ids.uuid(event.entityId());
    if (itemId == null) {
      LOG.warnf("EntityBlockChanged %s names no item (%s); nobody to tell", event.eventId(),
          event.entityId());
      return;
    }
    Set<UUID> holders =
        AgentClaim.<AgentClaim>list("entityId = ?1 and releasedAt is null", itemId).stream()
            .map(claim -> claim.agentId)
            .collect(Collectors.toSet());

    // The agents whose held items need it, each with those items' qualified ids, in order.
    Map<UUID, List<String>> held = new LinkedHashMap<>();
    for (String root : event.neededBy() == null ? List.<String>of() : event.neededBy()) {
      UUID rootId = Assignments.Ids.uuid(root);
      if (rootId == null || rootId.equals(itemId)) {
        continue;
      }
      for (AgentClaim claim :
          AgentClaim.<AgentClaim>list("entityId = ?1 and releasedAt is null", rootId)) {
        List<String> ids = held.computeIfAbsent(claim.agentId, ignored -> new ArrayList<>());
        if (!ids.contains(claim.qualifiedId)) {
          ids.add(claim.qualifiedId);
        }
      }
    }
    for (Map.Entry<UUID, List<String>> entry : held.entrySet()) {
      if (!holders.contains(entry.getKey())) {
        tell(
            agents.byId(entry.getKey()).orElse(null),
            event,
            "which " + joined(entry.getValue()) + (entry.getValue().size() == 1 ? " needs" : " need"));
      }
    }

    ProjectAgent filer = agents.bySubject(event.createdBy()).orElse(null);
    if (filer != null
        && !held.containsKey(filer.id)
        && !holders.contains(filer.id)
        && Objects.equals(filer.projectId, Assignments.Ids.uuid(event.projectId()))) {
      tell(filer, event, "which you filed");
    }
  }

  /** Queues the line for a RUNNING agent that did not make the change. */
  private static void tell(ProjectAgent agent, EntityBlockChanged event, String why) {
    if (agent == null || agent.desiredState != DesiredState.RUNNING) {
      return;
    }
    if (event.changedBy() != null && event.changedBy().equals(agent.tokenSubject)) {
      return;
    }
    Assignments.Turns.queue(agent, TurnKind.BLOCK, text(event, agent, why), event.eventId());
  }

  /** {@code (<item>, <why>, was blocked by <who>: <reason>)}. */
  static String text(EntityBlockChanged event, ProjectAgent agent, String why) {
    String item =
        present(event.qualifiedId())
            ? event.qualifiedId()
            : agent.projectSlug + "-" + event.number();
    String who = present(event.changedByName()) ? event.changedByName() : event.changedBy();
    StringBuilder line =
        new StringBuilder("(")
            .append(item)
            .append(", ")
            .append(why)
            .append(", was ")
            .append(event.blocked() ? "blocked" : "unblocked");
    if (present(who)) {
      line.append(" by ").append(who);
    }
    if (present(event.reason())) {
      line.append(": ").append(event.reason().strip());
    }
    return line.append(")").toString();
  }

  /** {@code a}, {@code a and b}, {@code a, b and c}. */
  static String joined(List<String> ids) {
    if (ids.size() == 1) {
      return ids.get(0);
    }
    return String.join(", ", ids.subList(0, ids.size() - 1)) + " and " + ids.get(ids.size() - 1);
  }

  private static boolean present(String value) {
    return value != null && !value.isBlank();
  }
}
