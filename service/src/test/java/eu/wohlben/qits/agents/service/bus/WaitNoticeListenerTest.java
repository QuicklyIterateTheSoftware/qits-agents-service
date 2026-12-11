package eu.wohlben.qits.agents.service.bus;

import static org.junit.jupiter.api.Assertions.assertEquals;

import eu.wohlben.qits.agents.service.entity.AgentTurn;
import eu.wohlben.qits.agents.service.entity.TurnKind;
import eu.wohlben.qits.agents.service.support.Fixtures;
import eu.wohlben.qits.eventstream.control.CanonicalJson;
import eu.wohlben.qits.eventstream.control.EventFrame;
import io.agroal.api.AgroalDataSource;
import io.quarkus.agroal.DataSource;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * {@code bus.WaitNoticeListener} (qits-3651), driven with frames shaped as qits-workspaces
 * publishes {@code ProjectAgentWaitNotice} (plus a field this copy does not know), the way {@link
 * WaitClosedListenerTest} drives the close. Called directly, so a redelivery here proves {@code
 * control.WaitNotices}' own idempotency.
 */
@QuarkusTest
class WaitNoticeListenerTest {

  static final UUID DEVELOPER = UUID.fromString("d0000000-0000-4000-8000-000000000005");

  static final String DEVELOPER_SUBJECT = Fixtures.subject(Fixtures.PROJECT, "developer");

  static final Instant AT = Instant.parse("2026-12-11T09:00:00Z");

  @Inject WaitNoticeListener listener;

  @Inject Fixtures fixtures;

  @Inject
  @DataSource("eventstream")
  AgroalDataSource eventstream;

  @BeforeEach
  void arrange() {
    fixtures.clear();
    Fixtures.recordEvents();
    fixtures.agent(DEVELOPER, "developer", 6);
  }

  static EventFrame notice(UUID eventId, String kind) {
    Map<String, Object> p = new LinkedHashMap<>();
    p.put("eventId", eventId.toString());
    p.put("waitId", UUID.randomUUID().toString());
    p.put("projectId", Fixtures.PROJECT);
    p.put("agentSubject", DEVELOPER_SUBJECT);
    p.put("workId", UUID.randomUUID().toString());
    p.put("workQualifiedId", "qits-3651");
    p.put("label", "branch ticket/qits-3651 live in qits-ci-service");
    p.put("kind", kind);
    p.put("branch", "ticket/qits-99");
    p.put("repository", "qits-ci-service");
    p.put("releaseRequestId", "0193a7c2-0000-7000-8000-000000000007");
    p.put("releaseRequestQualifiedId", "qits-ci-service-rr-7");
    p.put("matchedEventId", "0f3c2a4e-5b6c-47d8-8e9f-a0b1c2d3e4f5");
    p.put("occurredAt", AT.toString());
    p.put("aFieldFromTheFuture", "ignored");
    return new EventFrame(
        eventId.toString(), "ProjectAgentWaitNotice", AT, CanonicalJson.canonicalize(p), null, null,
        "dev");
  }

  List<AgentTurn> turns() {
    return fixtures.turns(DEVELOPER);
  }

  @Test
  void aJoinedBranchQueuesOneWaitTurn() {
    EventFrame frame = notice(UUID.randomUUID(), "JOINED");
    listener.onFrame(frame);
    listener.onFrame(frame);

    List<AgentTurn> turns = turns();
    assertEquals(1, turns.size(), "once, redelivered or not");
    assertEquals(TurnKind.WAIT, turns.get(0).kind);
    assertEquals(6, turns.get(0).generation);
    assertEquals(
        "(wait \"branch ticket/qits-3651 live in qits-ci-service\" for qits-3651:"
            + " ticket/qits-99 joined qits-ci-service-rr-7)",
        turns.get(0).text);
  }

  @Test
  void aSecondNoticeIsATurnOfItsOwn() {
    listener.onFrame(notice(UUID.randomUUID(), "JOINED"));
    listener.onFrame(notice(UUID.randomUUID(), "JOINED"));

    assertEquals(2, turns().size());
  }

  @Test
  void anUnknownKindQueuesNoTurn() {
    listener.onFrame(notice(UUID.randomUUID(), "SOMETHING_ELSE"));

    assertEquals(List.of(), turns());
  }

  @Test
  void aRetiredAgentQueuesNoTurn() {
    fixtures.retire(DEVELOPER);
    listener.onFrame(notice(UUID.randomUUID(), "JOINED"));

    assertEquals(List.of(), turns());
  }

  @Test
  void anUnreadablePayloadIsSettledUnhandled() {
    listener.onFrame(
        new EventFrame(
            UUID.randomUUID().toString(), "ProjectAgentWaitNotice", AT, "not json", null, null,
            "dev"));

    assertEquals(List.of(), turns());
  }

  /** Inside the claiming transaction, as {@link WaitClosedListenerTest} shows for the close. */
  @Test
  void aListenerCalledInsideTheClaimingTransactionStillWrites() {
    QuarkusTransaction.requiringNew()
        .run(
            () -> {
              enlistEventstream();
              listener.onFrame(notice(UUID.randomUUID(), "JOINED"));
            });

    assertEquals(1, turns().size());
  }

  private void enlistEventstream() {
    try (Connection connection = eventstream.getConnection();
        Statement statement = connection.createStatement()) {
      statement.execute("select 1");
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
