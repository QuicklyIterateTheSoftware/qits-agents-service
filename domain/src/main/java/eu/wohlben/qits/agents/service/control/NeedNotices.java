package eu.wohlben.qits.agents.service.control;

import eu.wohlben.qits.agents.service.entity.AgentClaim;
import eu.wohlben.qits.agents.service.entity.DesiredState;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import eu.wohlben.qits.agents.service.entity.TurnKind;
import eu.wohlben.qits.agents.service.events.EntityAssigned;
import eu.wohlben.qits.agents.service.events.EntityTransitioned;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jboss.logging.Logger;

/**
 * <b>NEED turns: activity on an item a held item needs</b> (qits-3023). qits-projects names, on the
 * event of a change, the roots of the items whose needs name the changed item ({@code neededBy}); an
 * agent with an open claim on one of those roots is told in one line, naming every held root that
 * needs it:
 *
 * <ul>
 *   <li>a status move ({@code EntityTransitioned}, an entry whose status changed): {@code (<item>,
 *       which <held> needs, moved to <STATUS> by <who>)} — the lines of a batch joined into one turn;
 *   <li>an assignment ({@code EntityAssigned}): {@code (<item>, which <held> needs, was assigned to
 *       <assignee> by <who>)}, or {@code was unassigned by <who>}.
 * </ul>
 *
 * <p>A comment is told by {@link CommentNotices} and a block by {@link BlockNotices}, each with
 * {@link #heldNeeding}. Nobody is told of their own change; an agent holding the changed item itself
 * hears through its own paths and nothing here; an assignment's new and previous assignee hear the
 * ASSIGNED turn instead; a non-RUNNING agent hears nothing. One turn per agent and event: a
 * redelivery queues nothing twice ({@code agent_turn_source_uq}, checked by a read first). An event
 * from a producer before qits-3023 carries no {@code neededBy} and tells nobody.
 */
@ApplicationScoped
public class NeedNotices {

  private static final Logger LOG = Logger.getLogger(NeedNotices.class);

  @Inject Agents agents;

  /** Applies one transition batch. */
  // Its own transaction on the agents datasource, never the listener's — see CommentNotices.
  @Transactional(Transactional.TxType.REQUIRES_NEW)
  public void transitioned(EntityTransitioned event) {
    if (event.entities() == null) {
      return;
    }
    Map<UUID, List<String>> lines = new LinkedHashMap<>();
    Map<UUID, String> changers = new LinkedHashMap<>();
    for (EntityTransitioned.Entity entity : event.entities()) {
      if (entity == null
          || entity.status() == null
          || Objects.equals(entity.status(), entity.statusBefore())) {
        continue;
      }
      UUID itemId = Assignments.Ids.uuid(entity.entityId());
      if (itemId == null) {
        continue;
      }
      String who = present(entity.changedByName()) ? entity.changedByName() : entity.changedBy();
      for (Map.Entry<UUID, List<String>> held : heldNeeding(itemId, entity.neededBy()).entrySet()) {
        ProjectAgent agent = agents.byId(held.getKey()).orElse(null);
        if (!listens(agent, entity.changedBy())) {
          continue;
        }
        String item = item(entity.qualifiedId(), agent, entity.number());
        String line =
            "("
                + item
                + ", "
                + which(held.getValue())
                + ", moved to "
                + entity.status()
                + (present(who) ? " by " + who : "")
                + ")";
        lines.computeIfAbsent(agent.id, ignored -> new ArrayList<>()).add(line);
      }
    }
    for (Map.Entry<UUID, List<String>> entry : lines.entrySet()) {
      agents
          .byId(entry.getKey())
          .ifPresent(
              agent ->
                  Assignments.Turns.queue(
                      agent, TurnKind.NEED, String.join("\n", entry.getValue()), event.eventId()));
    }
  }

  /** Applies one assignment. */
  // Its own transaction on the agents datasource, never the listener's — see CommentNotices.
  @Transactional(Transactional.TxType.REQUIRES_NEW)
  public void assigned(EntityAssigned event) {
    UUID itemId = Assignments.Ids.uuid(event.entityId());
    if (itemId == null) {
      LOG.debugf("EntityAssigned %s names no item (%s)", event.eventId(), event.entityId());
      return;
    }
    String who = present(event.changedByName()) ? event.changedByName() : event.changedBy();
    for (Map.Entry<UUID, List<String>> held : heldNeeding(itemId, event.neededBy()).entrySet()) {
      ProjectAgent agent = agents.byId(held.getKey()).orElse(null);
      if (!listens(agent, event.changedBy())
          || named(agent, event.assignee())
          || named(agent, event.previousAssignee())) {
        continue;
      }
      String what =
          present(event.assignee()) ? "was assigned to " + event.assignee() : "was unassigned";
      Assignments.Turns.queue(
          agent,
          TurnKind.NEED,
          "("
              + item(event.qualifiedId(), agent, event.number())
              + ", "
              + which(held.getValue())
              + ", "
              + what
              + (present(who) ? " by " + who : "")
              + ")",
          event.eventId());
    }
  }

  /**
   * The agents holding a root in {@code neededBy}, each with those roots' qualified ids in order —
   * leaving out every agent that holds {@code itemId} itself, and the item as its own root.
   */
  static Map<UUID, List<String>> heldNeeding(UUID itemId, List<String> neededBy) {
    Map<UUID, List<String>> held = new LinkedHashMap<>();
    if (neededBy == null || neededBy.isEmpty()) {
      return held;
    }
    for (String root : neededBy) {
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
    if (!held.isEmpty()) {
      Set<UUID> holders =
          AgentClaim.<AgentClaim>list("entityId = ?1 and releasedAt is null", itemId).stream()
              .map(claim -> claim.agentId)
              .collect(Collectors.toSet());
      held.keySet().removeAll(holders);
    }
    return held;
  }

  /** {@code which <held> needs}, or {@code which a and b need}. */
  static String which(List<String> held) {
    return "which " + BlockNotices.joined(held) + (held.size() == 1 ? " needs" : " need");
  }

  /** A RUNNING agent that did not make the change. */
  static boolean listens(ProjectAgent agent, String changedBy) {
    return agent != null
        && agent.desiredState == DesiredState.RUNNING
        && (changedBy == null || !changedBy.equals(agent.tokenSubject));
  }

  /** Whether {@code assignee} is this agent's roster name. */
  private static boolean named(ProjectAgent agent, String assignee) {
    return assignee != null
        && agent.name != null
        && agent.name.toLowerCase(Locale.ROOT).equals(assignee.strip().toLowerCase(Locale.ROOT));
  }

  private static String item(String qualifiedId, ProjectAgent agent, long number) {
    return present(qualifiedId) ? qualifiedId : agent.projectSlug + "-" + number;
  }

  private static boolean present(String value) {
    return value != null && !value.isBlank();
  }
}
