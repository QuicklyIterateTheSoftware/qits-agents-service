package eu.wohlben.qits.agents.service.control;

import eu.wohlben.qits.agents.service.entity.DesiredState;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import eu.wohlben.qits.agents.service.entity.TurnKind;
import eu.wohlben.qits.agents.service.events.ReleaseRequestThreadCommented;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * <b>THREAD turns from qits-release's {@code ReleaseRequestThreadCommented}</b> (qits-3639): a
 * comment on a release request's review thread tells the RUNNING agents of the event's project that
 * are named by it, once each: a recipient principal that is the agent's token subject, an anchor
 * branch added by it, or an {@code @<roster name>} mention (the matching of {@link CommentNotices}).
 * Never the author. The line is {@code (<author> commented on review thread <threadId> of
 * <releaseRequestQualifiedId>[ at <path>:<start>[-<end>]]; read it with `qits release-request
 * comments --request <releaseRequestQualifiedId>`)}, "edited a comment on" for an edit.
 *
 * <p>A redelivered event queues nothing twice ({@code agent_turn_source_uq}, checked by a read
 * first); the frame's id is the source event.
 */
@ApplicationScoped
public class ThreadNotices {

  private static final Logger LOG = Logger.getLogger(ThreadNotices.class);

  @Inject Agents agents;

  // Its own transaction, as CommentNotices.commented: the listener runs inside the eventstream
  // claim transaction and the agents datasource must not join it.
  @Transactional(Transactional.TxType.REQUIRES_NEW)
  public void commented(UUID eventId, ReleaseRequestThreadCommented event) {
    if (event.projectId() == null || event.projectId().isBlank()) {
      LOG.warnf("ReleaseRequestThreadCommented %s names no project; nobody to tell", eventId);
      return;
    }
    List<ProjectAgent> ofProject = agents.ofProject(event.projectId());
    if (ofProject.isEmpty()) {
      return;
    }
    Set<UUID> told = new HashSet<>();
    if (event.recipients() != null) {
      for (ReleaseRequestThreadCommented.Recipient r : event.recipients()) {
        if (r != null) {
          tell(ofProject, r.principal(), event, eventId, told);
        }
      }
    }
    if (event.anchorBranches() != null) {
      for (ReleaseRequestThreadCommented.AnchorBranch b : event.anchorBranches()) {
        if (b != null) {
          tell(ofProject, b.addedBy(), event, eventId, told);
        }
      }
    }
    if (event.mentions() != null) {
      for (String name : event.mentions()) {
        for (ProjectAgent agent : ofProject) {
          if (agent.name != null && agent.name.toLowerCase(Locale.ROOT).equals(name)) {
            tell(ofProject, agent.tokenSubject, event, eventId, told);
          }
        }
      }
    }
  }

  private static void tell(
      List<ProjectAgent> ofProject,
      String subject,
      ReleaseRequestThreadCommented event,
      UUID eventId,
      Set<UUID> told) {
    if (subject == null || subject.isBlank()) {
      return;
    }
    for (ProjectAgent agent : ofProject) {
      if (!subject.equals(agent.tokenSubject)
          || agent.desiredState != DesiredState.RUNNING
          || told.contains(agent.id)
          || subject.equals(event.author())) {
        continue;
      }
      told.add(agent.id);
      Assignments.Turns.queue(agent, TurnKind.THREAD, text(event), eventId);
    }
  }

  /** The line an agent receives. */
  static String text(ReleaseRequestThreadCommented event) {
    StringBuilder text =
        new StringBuilder("(")
            .append(event.author())
            .append(event.edited() ? " edited a comment on" : " commented on")
            .append(" review thread ")
            .append(event.threadId())
            .append(" of ")
            .append(event.releaseRequestQualifiedId());
    ReleaseRequestThreadCommented.Anchor anchor = event.anchor();
    if (anchor != null && anchor.path() != null && !anchor.path().isBlank()) {
      text.append(" at ").append(anchor.path()).append(':').append(anchor.lineStart());
      if (anchor.lineEnd() > anchor.lineStart()) {
        text.append('-').append(anchor.lineEnd());
      }
    }
    return text.append("; read it with `qits release-request comments --request ")
        .append(event.releaseRequestQualifiedId())
        .append("`)")
        .toString();
  }
}
