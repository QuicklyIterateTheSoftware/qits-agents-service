package eu.wohlben.qits.agents.service.control;

import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * <b>An event's {@code projectId}, read as the project's UUID or its slug</b> (epic qits-2909,
 * qits-3078). The publishers move that field from the UUID to the slug ({@code qits}); old events
 * keep the UUID for good, so every reader here accepts both and keys by the UUID.
 *
 * <p>A slug resolves through the project's agent rows first, else qits-projects' project list
 * ({@link ProjectDirectory}), and is remembered: a slug never changes.
 */
@ApplicationScoped
public class ProjectIds {

  private static final Pattern CANONICAL_UUID =
      Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

  @Inject ProjectDirectory directory;

  /** Slug to project id, as far as the rows or the directory have answered. */
  private final Map<String, UUID> bySlug = new ConcurrentHashMap<>();

  /**
   * The project's UUID: {@code project} itself when it is one, else the project with that slug.
   * Null for a blank value, or a slug neither the agent rows nor qits-projects know.
   *
   * @throws ProjectDirectory.Unavailable when qits-projects must be asked and cannot be: the event
   *     stays owed and is offered again, never dropped
   */
  public UUID resolve(String project) {
    if (project == null || project.isBlank()) {
      return null;
    }
    UUID id = uuid(project);
    if (id != null) {
      return id;
    }
    UUID known = bySlug.get(project);
    if (known != null) {
      return known;
    }
    ProjectAgent agent = ProjectAgent.find("projectSlug", project).firstResult();
    if (agent != null && agent.projectId != null) {
      bySlug.put(project, agent.projectId);
      return agent.projectId;
    }
    Map<String, UUID> all = directory.projectsBySlug();
    bySlug.putAll(all);
    return all.get(project);
  }

  /**
   * Whether {@code project} — an event's {@code projectId}, the UUID or the slug — names the
   * agent's project. Answers from the row alone, never asking qits-projects.
   */
  public static boolean names(ProjectAgent agent, String project) {
    if (agent == null || project == null || project.isBlank()) {
      return false;
    }
    UUID id = uuid(project);
    return id != null ? id.equals(agent.projectId) : project.equals(agent.projectSlug);
  }

  /** The value as a UUID when it is one in canonical form; a project slug never is. */
  static UUID uuid(String value) {
    if (value == null || !CANONICAL_UUID.matcher(value).matches()) {
      return null;
    }
    return UUID.fromString(value);
  }
}
