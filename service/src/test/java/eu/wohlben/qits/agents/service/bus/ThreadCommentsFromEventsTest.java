package eu.wohlben.qits.agents.service.bus;

import static org.junit.jupiter.api.Assertions.assertEquals;

import eu.wohlben.qits.agents.service.entity.AgentTurn;
import eu.wohlben.qits.agents.service.entity.DesiredState;
import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import eu.wohlben.qits.agents.service.entity.TurnKind;
import eu.wohlben.qits.agents.service.support.Fixtures;
import eu.wohlben.qits.eventstream.control.CanonicalJson;
import eu.wohlben.qits.eventstream.control.EventFrame;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * THREAD turns from qits-release's {@code ReleaseRequestThreadCommented} (qits-3639), driven through
 * the durable listener with frames shaped as the producer publishes them.
 */
@QuarkusTest
class ThreadCommentsFromEventsTest {

  static final UUID DEVELOPER = UUID.fromString("d0000000-0000-4000-8000-000000000001");
  static final UUID REVIEWER = UUID.fromString("d0000000-0000-4000-8000-000000000002");
  static final UUID PLANNER = UUID.fromString("d0000000-0000-4000-8000-000000000003");
  static final String DEVELOPER_SUBJECT = Fixtures.subject(Fixtures.PROJECT, "developer");
  static final String REVIEWER_SUBJECT = Fixtures.subject(Fixtures.PROJECT, "reviewer");
  static final String PLANNER_SUBJECT = Fixtures.subject(Fixtures.PROJECT, "planner");
  static final String TEXT =
      "(Ben commented on review thread t-1 of qits-rr-7 at src/A.java:3-5; read it with `qits"
          + " release-request comments --request qits-rr-7`)";

  @Inject ThreadCommentListener listener;

  @Inject Fixtures fixtures;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    Fixtures.recordEvents();
    fixtures.agent(DEVELOPER, "developer", 3);
    fixtures.agent(REVIEWER, "reviewer", 1);
    fixtures.agent(PLANNER, "planner", 1);
  }

  static EventFrame thread(
      UUID eventId,
      String author,
      boolean edited,
      List<String> mentions,
      List<String> recipients,
      List<String> anchorAddedBy) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("projectId", Fixtures.PROJECT_ID.toString());
    p.put("repoId", UUID.randomUUID().toString());
    p.put("repoName", "qits-x");
    p.put("requestId", UUID.randomUUID().toString());
    p.put("releaseRequestQualifiedId", "qits-rr-7");
    p.put("threadId", "t-1");
    p.put("commentId", UUID.randomUUID().toString());
    p.put("revision", edited ? 2 : 1);
    p.put("first", !edited);
    p.put("edited", edited);
    p.put("author", author);
    p.put("startedBy", author);
    Map<String, Object> anchor = new LinkedHashMap<>();
    anchor.put("path", "src/A.java");
    anchor.put("lineStart", 3);
    anchor.put("lineEnd", 5);
    anchor.put("outdated", false);
    p.put("anchor", anchor);
    p.put("excerpt", "look");
    p.put("mentions", mentions);
    p.put(
        "recipients",
        recipients.stream()
            .map(r -> Map.of("principal", r, "rules", List.of("participant")))
            .toList());
    p.put(
        "anchorBranches",
        anchorAddedBy.stream()
            .map(a -> Map.of("branch", "ticket/qits-1", "addedBy", a, "workQualifiedId", "qits-1"))
            .toList());
    p.put("aFieldFromTheFuture", 1);
    return new EventFrame(
        eventId.toString(),
        "ReleaseRequestThreadCommented",
        Instant.parse("2026-12-09T10:00:00Z"),
        CanonicalJson.canonicalize(p),
        null,
        null,
        "dev");
  }

  List<AgentTurn> turns(UUID agent) {
    return fixtures.turns(agent);
  }

  @Test
  void aRecipientAnAnchorBranchAndAMentionEachGetOneThreadTurn() {
    UUID event = UUID.randomUUID();
    listener.onFrame(
        thread(
            event,
            "Ben",
            false,
            List.of("planner"),
            List.of(DEVELOPER_SUBJECT, "someone-else"),
            List.of(REVIEWER_SUBJECT)));

    for (UUID agent : List.of(DEVELOPER, REVIEWER, PLANNER)) {
      List<AgentTurn> turns = turns(agent);
      assertEquals(1, turns.size());
      assertEquals(TurnKind.THREAD, turns.get(0).kind);
      assertEquals(TEXT, turns.get(0).text);
      assertEquals(event, turns.get(0).sourceEventId);
    }
  }

  @Test
  void anAgentNamedByEveryRuleHearsOnce() {
    listener.onFrame(
        thread(
            UUID.randomUUID(),
            "Ben",
            false,
            List.of("developer"),
            List.of(DEVELOPER_SUBJECT),
            List.of(DEVELOPER_SUBJECT)));

    assertEquals(1, turns(DEVELOPER).size());
    assertEquals(List.of(), turns(REVIEWER));
  }

  @Test
  void theAuthorIsNeverTold() {
    listener.onFrame(
        thread(
            UUID.randomUUID(),
            DEVELOPER_SUBJECT,
            true,
            List.of("developer"),
            List.of(DEVELOPER_SUBJECT, REVIEWER_SUBJECT),
            List.of(DEVELOPER_SUBJECT)));

    assertEquals(List.of(), turns(DEVELOPER));
    List<AgentTurn> reviewer = turns(REVIEWER);
    assertEquals(1, reviewer.size());
    assertEquals(
        "(" + DEVELOPER_SUBJECT + " edited a comment on review thread t-1 of qits-rr-7 at"
            + " src/A.java:3-5; read it with `qits release-request comments --request qits-rr-7`)",
        reviewer.get(0).text);
  }

  @Test
  void anAgentThatIsNotRunningIsNotTold() {
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              ProjectAgent agent = ProjectAgent.findById(REVIEWER);
              agent.desiredState = DesiredState.RETIRED;
            });
    listener.onFrame(
        thread(
            UUID.randomUUID(),
            "Ben",
            false,
            List.of("reviewer"),
            List.of(REVIEWER_SUBJECT),
            List.of(REVIEWER_SUBJECT)));

    assertEquals(List.of(), turns(REVIEWER));
  }

  @Test
  void aRedeliveryQueuesNothingTwice() {
    UUID event = UUID.randomUUID();
    EventFrame frame =
        thread(event, "Ben", false, List.of(), List.of(DEVELOPER_SUBJECT), List.of());
    listener.onFrame(frame);
    listener.onFrame(frame);

    assertEquals(1, turns(DEVELOPER).size());
  }
}
