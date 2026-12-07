package eu.wohlben.qits.agents.service.roster;

/**
 * A roster file that breaks a rule of {@link RosterFiles} or {@link AgentRosters#validate}. The
 * message names the file or project, the agent where one is involved, and the field, so the author
 * can fix the file without a debugger.
 */
public final class InvalidAgentRosterException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public InvalidAgentRosterException(String message) {
    super(message);
  }
}
