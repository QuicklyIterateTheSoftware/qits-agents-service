package eu.wohlben.qits.agents.service.bus;

import eu.wohlben.qits.agents.service.control.NeedNotices;
import eu.wohlben.qits.agents.service.events.EntityAssigned;
import eu.wohlben.qits.agents.service.events.EntityTransitioned;
import eu.wohlben.qits.eventstream.QitsDurableEventListener;
import eu.wohlben.qits.eventstream.control.CanonicalJson;
import eu.wohlben.qits.eventstream.control.EventFrame;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Set;
import org.jboss.logging.Logger;

/**
 * qits-projects' {@code EntityTransitioned} and {@code EntityAssigned}, consumed durably and applied
 * by {@link NeedNotices} (qits-3023): a status move or an assignment of an item a held item needs
 * becomes a NEED turn. Thin, as {@link BlockListener} is, with the same poison rule. A consumption
 * of its own beside {@code agents-assignments}, {@code agents-claim-closures} and the {@code eval-*}
 * ones, so a failure here holds none of them back.
 */
@ApplicationScoped
public class NeedListener implements QitsDurableEventListener {

  private static final Logger LOG = Logger.getLogger(NeedListener.class);

  /** The storage key, not a label (see {@link AssignmentListener#CONSUMER_ID}). */
  static final String CONSUMER_ID = "agents-needs";

  static final String TRANSITIONED = "EntityTransitioned";

  static final String ASSIGNED = "EntityAssigned";

  @Inject NeedNotices notices;

  @Override
  public String consumerId() {
    return CONSUMER_ID;
  }

  @Override
  public Set<String> signatures() {
    return Set.of(TRANSITIONED, ASSIGNED);
  }

  /** Consume from now: a change from before the service ran tells nobody. */
  @Override
  public boolean replayFromEpoch() {
    return false;
  }

  @Override
  public void onFrame(EventFrame frame) {
    if (TRANSITIONED.equals(frame.name())) {
      EntityTransitioned event = decode(frame, EntityTransitioned.class);
      if (event != null) {
        notices.transitioned(event);
      }
    } else if (ASSIGNED.equals(frame.name())) {
      EntityAssigned event = decode(frame, EntityAssigned.class);
      if (event != null) {
        notices.assigned(event);
      }
    }
  }

  /** The payload as {@code type}, or null (logged) when it will not bind: poison, settled. */
  private static <T> T decode(EventFrame frame, Class<T> type) {
    try {
      return CanonicalJson.payloadTo(frame.payload(), type);
    } catch (RuntimeException unreadable) {
      LOG.warnf(
          "%s %s carried an unreadable payload, settled unhandled: %s",
          frame.name(), frame.id(), unreadable.toString());
      return null;
    }
  }
}
