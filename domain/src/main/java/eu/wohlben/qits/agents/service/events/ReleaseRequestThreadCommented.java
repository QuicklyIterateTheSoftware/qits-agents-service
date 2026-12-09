package eu.wohlben.qits.agents.service.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.quarkus.runtime.annotations.RegisterForReflection;
import java.util.List;

/**
 * <b>Consumed, not published</b>: this service's copy of qits-release's {@code
 * ReleaseRequestThreadCommented} (qits-3639), read off the durable consumption {@code
 * agents-thread-comments} ({@code bus/ThreadCommentListener}) and applied by {@code
 * control/ThreadNotices}. One per comment write on a release request's review thread: a create, a
 * reply or an edit.
 *
 * <p>Bound by name and lenient to fields this copy does not know. The payload carries no {@code
 * eventId}: the frame's id stands in for it.
 *
 * @param projectId the project's id or slug
 * @param author the writer's principal; never told
 * @param edited the write was an edit of an earlier comment
 * @param mentions lower-cased {@code @names} of the body, each once
 * @param recipients every principal to tell, author excluded
 * @param anchorBranches the sources of the fold whose change covers the anchored lines
 */
@RegisterForReflection
@JsonIgnoreProperties(ignoreUnknown = true)
public record ReleaseRequestThreadCommented(
    String projectId,
    String repoId,
    String repoName,
    String requestId,
    String releaseRequestQualifiedId,
    String threadId,
    String commentId,
    int revision,
    boolean first,
    boolean edited,
    String author,
    String startedBy,
    Anchor anchor,
    String excerpt,
    List<String> mentions,
    List<Recipient> recipients,
    List<AnchorBranch> anchorBranches) {

  /** The anchored lines; null when the thread has none. */
  @RegisterForReflection
  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Anchor(String path, int lineStart, int lineEnd, boolean outdated) {}

  /** A principal to tell and why. */
  @RegisterForReflection
  @JsonIgnoreProperties(ignoreUnknown = true)
  public record Recipient(String principal, List<String> rules) {}

  /** A source of the fold covering the anchor. */
  @RegisterForReflection
  @JsonIgnoreProperties(ignoreUnknown = true)
  public record AnchorBranch(String branch, String addedBy, String workQualifiedId) {}
}
