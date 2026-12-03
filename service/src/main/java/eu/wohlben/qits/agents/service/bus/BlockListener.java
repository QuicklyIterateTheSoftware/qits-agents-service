package eu.wohlben.qits.agents.service.bus;

import eu.wohlben.qits.agents.service.control.BlockNotices;
import eu.wohlben.qits.agents.service.events.EntityBlockChanged;
import eu.wohlben.qits.eventstream.QitsDurableEventListener;
import eu.wohlben.qits.eventstream.control.CanonicalJson;
import eu.wohlben.qits.eventstream.control.EventFrame;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Set;
import org.jboss.logging.Logger;

/**
 * qits-projects' {@code EntityBlockChanged}, consumed durably and applied by {@link BlockNotices}
 * (qits-3085): a block or unblock of an item an agent filed or its held work needs becomes a BLOCK
 * turn. Thin, as {@link CommentListener} is, with the same poison rule. A consumption of its own
 * beside {@code eval-blocks}, which replays from the epoch and must never queue a turn.
 */
@ApplicationScoped
public class BlockListener implements QitsDurableEventListener {

  private static final Logger LOG = Logger.getLogger(BlockListener.class);

  /** The storage key, not a label (see {@link AssignmentListener#CONSUMER_ID}). */
  static final String CONSUMER_ID = "agents-blocks";

  static final String SIGNATURE = "EntityBlockChanged";

  @Inject BlockNotices notices;

  @Override
  public String consumerId() {
    return CONSUMER_ID;
  }

  @Override
  public Set<String> signatures() {
    return Set.of(SIGNATURE);
  }

  /** Consume from now: a block from before the service ran tells nobody. */
  @Override
  public boolean replayFromEpoch() {
    return false;
  }

  @Override
  public void onFrame(EventFrame frame) {
    EntityBlockChanged event;
    try {
      event = CanonicalJson.payloadTo(frame.payload(), EntityBlockChanged.class);
    } catch (RuntimeException unreadable) {
      LOG.warnf(
          "%s %s carried an unreadable payload, settled unhandled: %s",
          frame.name(), frame.id(), unreadable.toString());
      return;
    }
    notices.blockChanged(event);
  }
}
