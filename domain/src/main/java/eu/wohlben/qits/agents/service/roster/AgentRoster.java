package eu.wohlben.qits.agents.service.roster;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The agents one project keeps running: the content of {@code agents/<project>.yml}. Construction
 * never validates; {@link AgentRosters#validate} does. A {@code null} list stays {@code null} so
 * validation can name it; any other list is snapshotted.
 *
 * @param project the project's slug, e.g. {@code "qits"}; the file name without {@code .yml}
 * @param agents the agents the project keeps running; at least one
 */
public record AgentRoster(String project, List<Agent> agents) {

  public AgentRoster {
    agents = agents == null ? null : Collections.unmodifiableList(new ArrayList<>(agents));
  }
}
