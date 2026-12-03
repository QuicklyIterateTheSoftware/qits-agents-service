package eu.wohlben.qits.agents.service.events;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import io.quarkus.runtime.annotations.RegisterForReflection;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * <b>Consumed, not published</b>: this service's copy of qits-projects' {@code EntityBlockChanged}, read off the
 * durable consumption {@code eval-blocks} ({@code bus/EvalBlocksListener}) into the evaluation ledger
 * (epic qits-2521), and off {@code agents-blocks} ({@code bus/BlockListener}) into the BLOCK turns of
 * {@code control/BlockNotices} (qits-3085). An item's blocked flag was set or cleared.
 *
 * <p>Bound by name and lenient to fields this copy does not know; a field the producer leaves out
 * binds as null. It is deliberately not a {@code QitsEvent}: nothing here publishes it.
 *
 * @param reason the stated blocker of a block, the stated reason of an unblock (absent when none),
 *     or {@code cleared by transition to <STATUS>}
 * @param changedByName the readable twin of {@code changedBy} (qits-2952); absent from an older
 *     producer
 * @param createdBy the principal that filed the item (qits-3085) — an agent's token subject for an
 *     item an agent filed; absent from an older producer
 * @param neededBy the root items, as entity ids, of every item whose needs name this one
 *     (qits-3085); absent from an older producer, empty when nothing needs it
 */
@RegisterForReflection
@JsonIgnoreProperties(ignoreUnknown = true)
public record EntityBlockChanged(
    UUID eventId,
    String entityId,
    String projectId,
    String archetype,
    long number,
    String qualifiedId,
    String status,
    boolean blocked,
    String reason,
    String changedBy,
    String changedByName,
    Instant changedAt,
    String createdBy,
    List<String> neededBy) {}
