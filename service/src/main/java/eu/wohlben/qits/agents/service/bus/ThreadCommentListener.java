package eu.wohlben.qits.agents.service.bus;

import eu.wohlben.qits.agents.service.control.ThreadNotices;
import eu.wohlben.qits.agents.service.events.ReleaseRequestThreadCommented;
import eu.wohlben.qits.eventstream.QitsDurableEventListener;
import eu.wohlben.qits.eventstream.control.CanonicalJson;
import eu.wohlben.qits.eventstream.control.EventFrame;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Set;
import java.util.UUID;
import org.jboss.logging.Logger;

/**
 * qits-release's {@code ReleaseRequestThreadCommented} (qits-3639), consumed durably and applied by
 * {@link ThreadNotices}: a comment on a review thread becomes a THREAD turn for each project agent
 * it names. Thin, with the same poison rule as {@link CommentListener}.
 */
@ApplicationScoped
public class ThreadCommentListener implements QitsDurableEventListener {

  private static final Logger LOG = Logger.getLogger(ThreadCommentListener.class);

  /** The storage key, not a label (see {@link AssignmentListener#CONSUMER_ID}). */
  static final String CONSUMER_ID = "agents-thread-comments";

  static final String SIGNATURE = "ReleaseRequestThreadCommented";

  @Inject ThreadNotices notices;

  @Override
  public String consumerId() {
    return CONSUMER_ID;
  }

  @Override
  public Set<String> signatures() {
    return Set.of(SIGNATURE);
  }

  /** Consume from now: a comment from before the service ran tells nobody. */
  @Override
  public boolean replayFromEpoch() {
    return false;
  }

  @Override
  public void onFrame(EventFrame frame) {
    ReleaseRequestThreadCommented event;
    UUID eventId;
    try {
      event = CanonicalJson.payloadTo(frame.payload(), ReleaseRequestThreadCommented.class);
      eventId = UUID.fromString(frame.id());
    } catch (RuntimeException unreadable) {
      LOG.warnf(
          "%s %s carried an unreadable payload, settled unhandled: %s",
          frame.name(), frame.id(), unreadable.toString());
      return;
    }
    notices.commented(eventId, event);
  }
}
