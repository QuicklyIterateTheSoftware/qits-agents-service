package eu.wohlben.qits.agents.service.entity;

/**
 * Where an agent's move to another execution target stands (qits-3212). REQUESTED, PACKED, MOVING
 * and RESTORING are open — at most one per agent; DONE, REFUSED and FAILED are final.
 *
 * <ul>
 *   <li>REQUESTED: asked for; the daemon checks and packs, then reports READY or REFUSED.
 *   <li>PACKED: the daemon is done (or was skipped by force); the lease is ended and the work
 *       volume purged.
 *   <li>MOVING: the volume is gone; a new lease is asked for, pinned to or avoiding a target.
 *   <li>RESTORING: the new lease is asked for; the daemon in it restores the bundle and reports
 *       RESTORED.
 * </ul>
 */
public enum MigrationState {
  REQUESTED,
  PACKED,
  MOVING,
  RESTORING,
  DONE,
  REFUSED,
  FAILED;

  /** DONE, REFUSED and FAILED: the move is over. */
  public boolean isFinal() {
    return this == DONE || this == REFUSED || this == FAILED;
  }

  /**
   * REQUESTED, PACKED and MOVING: the runtime's ordinary leasing (ask, observe, re-ask, roll) holds
   * off the agent while the move owns its lease.
   */
  public boolean holdsTheLease() {
    return this == REQUESTED || this == PACKED || this == MOVING;
  }
}
