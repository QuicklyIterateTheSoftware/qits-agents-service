package eu.wohlben.qits.agents.service.roster;

import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The rules every roster obeys. {@link RosterFiles} applies them to each file it reads, and {@link
 * eu.wohlben.qits.agents.service.control.RosterReconcile#reconcile(List)} to every roster a suite
 * hands it, so a test roster is judged exactly like a file.
 */
public final class AgentRosters {

  /** An agent name: lowercase, starts with a letter, at most 32 characters. */
  public static final Pattern NAME = Pattern.compile("[a-z][a-z0-9-]{0,31}");

  /** A project slug: lowercase, starts with a letter, at most 63 characters. */
  public static final Pattern PROJECT = Pattern.compile("[a-z][a-z0-9-]{0,62}");

  /**
   * A Claude Code plugin id, {@code <plugin>@<marketplace>}: each part lowercase, starting with a
   * letter or digit, at most 64 characters.
   */
  public static final Pattern PLUGIN =
      Pattern.compile("[a-z0-9][a-z0-9-]{0,63}@[a-z0-9][a-z0-9-]{0,63}");

  static final int DESCRIPTION_MAX = 200;

  private AgentRosters() {}

  /**
   * Checks every rule and returns the roster unchanged.
   *
   * @throws InvalidAgentRosterException naming the first rule broken
   */
  public static AgentRoster validate(AgentRoster roster) {
    if (roster == null) {
      throw new InvalidAgentRosterException("roster is null");
    }
    String project = roster.project();
    if (project == null || !PROJECT.matcher(project).matches()) {
      throw new InvalidAgentRosterException(
          "roster: field project " + quote(project) + " must match " + PROJECT.pattern());
    }
    String where = "project " + project;
    List<Agent> agents = roster.agents();
    if (agents == null || agents.isEmpty()) {
      throw new InvalidAgentRosterException(
          where + ": field agents must declare at least one agent");
    }
    Set<String> names = new HashSet<>();
    for (int i = 0; i < agents.size(); i++) {
      Agent agent = agents.get(i);
      if (agent == null) {
        throw new InvalidAgentRosterException(where + ": field agents[" + i + "] is null");
      }
      String name = agent.name();
      if (name == null || !NAME.matcher(name).matches()) {
        throw new InvalidAgentRosterException(
            where
                + ", agents["
                + i
                + "]: field name "
                + quote(name)
                + " must match "
                + NAME.pattern());
      }
      if (!names.add(name)) {
        throw new InvalidAgentRosterException(
            where + ", agent " + name + ": field name is declared twice");
      }
      validateAgent(where + ", agent " + name, agent);
    }
    return roster;
  }

  private static void validateAgent(String where, Agent agent) {
    String description = agent.description();
    if (description == null
        || description.isEmpty()
        || description.length() > DESCRIPTION_MAX) {
      throw new InvalidAgentRosterException(
          where + ": field description must be 1.." + DESCRIPTION_MAX + " characters");
    }
    if (description.indexOf('\n') >= 0 || description.indexOf('\r') >= 0) {
      throw new InvalidAgentRosterException(where + ": field description must be one line");
    }
    requireText(where, "brief", agent.brief());
    requireText(where, "recoveryPrompt", agent.recoveryPrompt());
    requireOptionalText(where, "model", agent.model());
    requireOptionalText(where, "effort", agent.effort());
    requirePlugins(where, agent.disabledPlugins());
  }

  private static void requirePlugins(String where, List<String> plugins) {
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < plugins.size(); i++) {
      String plugin = plugins.get(i);
      if (plugin == null || !PLUGIN.matcher(plugin).matches()) {
        throw new InvalidAgentRosterException(
            where
                + ": field disabledPlugins["
                + i
                + "] "
                + quote(plugin)
                + " must match "
                + PLUGIN.pattern());
      }
      if (!seen.add(plugin)) {
        throw new InvalidAgentRosterException(
            where + ": field disabledPlugins names " + quote(plugin) + " twice");
      }
    }
  }

  private static void requireText(String where, String field, String value) {
    if (value == null || value.isBlank()) {
      throw new InvalidAgentRosterException(where + ": field " + field + " must not be blank");
    }
  }

  private static void requireOptionalText(String where, String field, Optional<String> value) {
    if (value.isPresent() && value.get().isBlank()) {
      throw new InvalidAgentRosterException(
          where + ": field " + field + " must not be blank when present");
    }
  }

  private static String quote(String value) {
    return value == null ? "null" : "\"" + value + "\"";
  }
}
