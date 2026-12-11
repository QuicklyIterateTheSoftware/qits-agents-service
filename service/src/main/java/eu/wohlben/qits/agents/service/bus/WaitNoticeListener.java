package eu.wohlben.qits.agents.service.bus;

import eu.wohlben.qits.agents.service.control.WaitNotices;
import eu.wohlben.qits.agents.service.events.ProjectAgentWaitNotice;
import eu.wohlben.qits.eventstream.QitsDurableEventListener;
import eu.wohlben.qits.eventstream.control.CanonicalJson;
import eu.wohlben.qits.eventstream.control.EventFrame;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Set;
import org.jboss.logging.Logger;

/**
 * qits-workspaces' {@code ProjectAgentWaitNotice} (qits-3651), consumed durably and applied by
 * {@link WaitNotices}: news on a project agent's still-open wait (another branch joined its
 * release request) becomes a WAIT turn in its inbox. Thin, as {@link WaitClosedListener} is, with
 * the same poison rule.
 */
@ApplicationScoped
public class WaitNoticeListener implements QitsDurableEventListener {

  private static final Logger LOG = Logger.getLogger(WaitNoticeListener.class);

  /** The storage key, not a label (see {@link AssignmentListener#CONSUMER_ID}). */
  static final String CONSUMER_ID = "agents-wait-notices";

  static final String SIGNATURE = "ProjectAgentWaitNotice";

  @Inject WaitNotices notices;

  @Override
  public String consumerId() {
    return CONSUMER_ID;
  }

  @Override
  public Set<String> signatures() {
    return Set.of(SIGNATURE);
  }

  /** Consume from now: a notice published before the service ran tells nobody. */
  @Override
  public boolean replayFromEpoch() {
    return false;
  }

  @Override
  public void onFrame(EventFrame frame) {
    ProjectAgentWaitNotice event;
    try {
      event = CanonicalJson.payloadTo(frame.payload(), ProjectAgentWaitNotice.class);
    } catch (RuntimeException unreadable) {
      LOG.warnf(
          "%s %s carried an unreadable payload, settled unhandled: %s",
          frame.name(), frame.id(), unreadable.toString());
      return;
    }
    notices.waitNoticed(event);
  }
}
