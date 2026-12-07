package eu.wohlben.qits.agents.service.support;

import eu.wohlben.qits.agents.runtime.AgentSpecs;
import eu.wohlben.qits.agents.runtime.SystemLeasesApi.Lease;
import eu.wohlben.qits.agents.runtime.SystemLeasesApi.LeaseSpec;
import eu.wohlben.qits.agents.runtime.SystemLeasesApi.LeaseSpecView;
import eu.wohlben.qits.agents.runtime.SystemLeasesApi.WorkVolumePurge;
import eu.wohlben.qits.agents.runtime.SystemLeasesClient;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * qits-system's lease doors as a map, recording every write (create, roll, end, purge) the runtime
 * sends. A created lease is QUEUED with the hash of the spec it was sent, as qits-system answers,
 * and no target yet; a held lease that is not QUEUED runs on {@link #TARGET} unless told otherwise.
 * An end answers ENDED, or ENDING while {@link #endAnswersEnding}. A purge (qits-3212) answers 202
 * unless {@link #purgeStatus} says 404 or 409 ({@code WORK_VOLUME_IN_USE}). It extends the
 * deployable's bean because QuarkusMock replaces a bean only with an instance of its own class.
 */
public class FakeSystem extends SystemLeasesClient {

  /** The target a held, placed lease runs on unless one is named. */
  public static final UUID TARGET = UUID.fromString("0a0a0a0a-0000-4000-8000-00000000000a");

  /** One write the runtime sent; a purge names the agent its work key does. */
  public record Call(String operation, UUID leaseId, UUID agentId, LeaseSpec spec) {}

  /** Where one create asked for its lease (qits-3212); both null for an ordinary lease. */
  public record Placement(UUID agentId, UUID pinTargetId, UUID avoidTargetId) {}

  public final Map<UUID, Lease> leases = Collections.synchronizedMap(new LinkedHashMap<>());

  public final List<Call> calls = Collections.synchronizedList(new ArrayList<>());

  /** Every create's placement, in order. */
  public final List<Placement> placements = Collections.synchronizedList(new ArrayList<>());

  /** The project each create stated, by agent (qits-2907); an agent asked for with none is absent. */
  public final Map<UUID, UUID> projects = Collections.synchronizedMap(new LinkedHashMap<>());

  /** What the next purges answer: 202 (the default), 404 or 409. */
  public volatile int purgeStatus = 202;

  /** True: an end answers ENDING, and the lease stays ENDING until {@link #move}d. */
  public volatile boolean endAnswersEnding;

  /** A lease qits-system holds for {@code agentId}, in {@code state}, running a spec of this hash. */
  public UUID hold(UUID agentId, String state, String specHash) {
    return hold(agentId, state, specHash, null);
  }

  /** {@link #hold(UUID, String, String)}, answering {@code image} as the lease's spec image. */
  public UUID hold(UUID agentId, String state, String specHash, String image) {
    return hold(agentId, state, specHash, image, "QUEUED".equals(state) ? null : TARGET);
  }

  /** {@link #hold(UUID, String, String, String)}, placed on {@code targetId}. */
  public UUID hold(UUID agentId, String state, String specHash, String image, UUID targetId) {
    UUID id = UUID.randomUUID();
    leases.put(id, lease(id, agentId, state, specHash, null, image, targetId));
    return id;
  }

  /** Moves a held lease to {@code state}. */
  public void move(UUID leaseId, String state, Integer exitCode) {
    Lease was = leases.get(leaseId);
    leases.put(
        leaseId,
        new Lease(
            was.id(), was.slotType(), was.ownerRef(), was.workKey(), state, was.specHash(), exitCode,
            null, was.spec(), was.targetId()));
  }

  public List<Call> writes() {
    synchronized (calls) {
      return List.copyOf(calls);
    }
  }

  public List<Call> writes(String operation) {
    return writes().stream().filter(c -> c.operation().equals(operation)).toList();
  }

  @Override
  public Lease create(UUID agentId, UUID projectId, LeaseSpec spec) {
    return create(agentId, projectId, spec, null, null);
  }

  @Override
  public Lease create(
      UUID agentId, UUID projectId, LeaseSpec spec, UUID pinTargetId, UUID avoidTargetId) {
    calls.add(new Call("create", null, agentId, spec));
    placements.add(new Placement(agentId, pinTargetId, avoidTargetId));
    if (projectId != null) {
      projects.put(agentId, projectId);
    }
    // A live lease already holding the agent's work key: qits-system refuses a second one.
    if (leases.values().stream()
            .anyMatch(l -> l.ownerRef().equals(agentId.toString()) && l.leaseState().live())) {
      throw new LeaseRefused(409, LEASE_EXISTS, "a live lease holds agent-" + agentId, null);
    }
    UUID id = UUID.randomUUID();
    Lease lease = lease(id, agentId, "QUEUED", AgentSpecs.hash(spec), null, spec.image(), null);
    leases.put(id, lease);
    return lease;
  }

  @Override
  public Optional<Lease> get(UUID leaseId) {
    return Optional.ofNullable(leases.get(leaseId));
  }

  @Override
  public List<Lease> list() {
    synchronized (leases) {
      return List.copyOf(leases.values());
    }
  }

  @Override
  public Lease replaceSpec(UUID leaseId, LeaseSpec spec) {
    calls.add(new Call("roll", leaseId, null, spec));
    Lease was = leases.get(leaseId);
    if (was == null) {
      throw new LeaseRefused(404, null, "no lease " + leaseId, null);
    }
    Lease rolled =
        new Lease(
            was.id(),
            was.slotType(),
            was.ownerRef(),
            was.workKey(),
            was.state(),
            AgentSpecs.hash(spec),
            null,
            null,
            new LeaseSpecView(spec.image()),
            was.targetId());
    leases.put(leaseId, rolled);
    return rolled;
  }

  @Override
  public Optional<Lease> end(UUID leaseId) {
    calls.add(new Call("end", leaseId, null, null));
    Lease was = leases.get(leaseId);
    if (was == null) {
      return Optional.empty();
    }
    Lease ended =
        new Lease(
            was.id(), was.slotType(), was.ownerRef(), was.workKey(),
            endAnswersEnding ? "ENDING" : "ENDED", was.specHash(), was.exitCode(), null, was.spec(),
            was.targetId());
    leases.put(leaseId, ended);
    return Optional.of(ended);
  }

  @Override
  public Optional<WorkVolumePurge> purgeWorkVolume(String workKey) {
    UUID agentId = UUID.fromString(workKey.substring("agent-".length()));
    calls.add(new Call("purge", null, agentId, null));
    return switch (purgeStatus) {
      case 404 -> Optional.empty();
      case 409 ->
          throw new LeaseRefused(
              409, WORK_VOLUME_IN_USE, "a live lease holds work volume " + workKey, null);
      default ->
          Optional.of(
              new WorkVolumePurge(
                  "qits-agents", workKey, TARGET, "qits-system-runner-work-" + workKey,
                  Instant.now()));
    };
  }

  private static Lease lease(
      UUID id,
      UUID agentId,
      String state,
      String specHash,
      Integer exitCode,
      String image,
      UUID targetId) {
    return new Lease(
        id,
        SLOT_TYPE,
        agentId.toString(),
        workKey(agentId),
        state,
        specHash,
        exitCode,
        null,
        image == null ? null : new LeaseSpecView(image),
        targetId);
  }
}
