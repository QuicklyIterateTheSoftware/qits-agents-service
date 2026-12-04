package eu.wohlben.qits.agents.service.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import eu.wohlben.qits.eventstream.control.CanonicalJson;
import eu.wohlben.qits.eventstream.control.EventFrame;
import java.util.List;

/**
 * The two forms an event's {@code projectId} takes (epic qits-2909, qits-3078): the project's UUID,
 * which every event carried so far and old ones keep for good, and its slug, which the publishers
 * move to.
 */
public final class ProjectForms {

  /** The project's UUID and its slug, in that order. */
  public static final List<String> BOTH = List.of(Fixtures.PROJECT_ID.toString(), Fixtures.PROJECT);

  private ProjectForms() {}

  /** The frame with every {@code projectId} — the payload's, and each {@code entities[]}'s — set. */
  public static EventFrame naming(EventFrame frame, String project) {
    ObjectNode payload = (ObjectNode) CanonicalJson.parse(frame.payload());
    payload.put("projectId", project);
    JsonNode entities = payload.get("entities");
    if (entities != null && entities.isArray()) {
      entities.forEach(entity -> ((ObjectNode) entity).put("projectId", project));
    }
    return new EventFrame(
        frame.id(),
        frame.name(),
        frame.occurredAt(),
        CanonicalJson.canonicalize(payload),
        frame.description(),
        frame.parentId(),
        frame.environment());
  }
}
