package eu.wohlben.qits.agents.service.entity;

/**
 * Why a turn was queued: a new generation's recovery prompt, an assignment of an item to the agent,
 * a comment on an item it holds, a declared wait closing (qits-2597), or a block or unblock of an
 * item it filed or its held work needs (qits-3085), or a comment, status move or assignment on an
 * item its held work needs (qits-3023), or a comment on a release request review thread that names
 * the agent (qits-3639, THREAD). The {@code kind} column is
 * {@code varchar(16)} with no check constraint, so a new value needs no migration.
 */
public enum TurnKind {
  RECOVERY,
  ASSIGNED,
  COMMENTED,
  WAIT,
  BLOCK,
  NEED,
  THREAD
}
