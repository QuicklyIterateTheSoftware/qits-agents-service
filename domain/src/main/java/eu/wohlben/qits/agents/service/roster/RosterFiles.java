package eu.wohlben.qits.agents.service.roster;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.YAMLException;

/**
 * Reads the roster files: {@code agents/<project>.yml} on the classpath, one per project, the file
 * name being the project's slug. A native image cannot list a classpath directory, so the caller
 * names the projects ({@code qits.agents.roster-projects}) and each named file must exist.
 *
 * <p>Strict on purpose: an unknown key, at the top or in an agent, a value of the wrong type, a
 * repeated key or a missing {@code agents} list throws {@link InvalidAgentRosterException} naming
 * the file and the field. A typo such as {@code disabledPlugin} would otherwise drop the setting
 * without a word. Every roster read is then checked by {@link AgentRosters#validate}.
 */
public final class RosterFiles {

  /** The classpath directory the files live in. */
  public static final String DIRECTORY = "agents";

  private static final Set<String> TOP_KEYS = Set.of("agents");

  private static final Set<String> AGENT_KEYS =
      Set.of(
          "name", "description", "brief", "recoveryPrompt", "model", "effort", "disabledPlugins");

  private RosterFiles() {}

  /** The classpath path of a project's roster file: {@code agents/<project>.yml}. */
  public static String path(String project) {
    return DIRECTORY + "/" + project + ".yml";
  }

  /**
   * The roster of every named project, read from the class loader and validated, in the order
   * named.
   *
   * @throws InvalidAgentRosterException when a file is missing or breaks a rule, or a project is
   *     named twice
   */
  public static List<AgentRoster> load(ClassLoader classLoader, List<String> projects) {
    List<AgentRoster> rosters = new ArrayList<>();
    Set<String> seen = new HashSet<>();
    for (String project : projects) {
      if (project == null || !AgentRosters.PROJECT.matcher(project).matches()) {
        throw new InvalidAgentRosterException(
            "qits.agents.roster-projects names "
                + (project == null ? "null" : "\"" + project + "\"")
                + ", which is no project slug ("
                + AgentRosters.PROJECT.pattern()
                + ")");
      }
      if (!seen.add(project)) {
        throw new InvalidAgentRosterException(
            "qits.agents.roster-projects names project " + project + " twice");
      }
      rosters.add(parse(project, read(classLoader, path(project), project)));
    }
    return List.copyOf(rosters);
  }

  private static String read(ClassLoader classLoader, String path, String project) {
    try (InputStream in = classLoader.getResourceAsStream(path)) {
      if (in == null) {
        throw new InvalidAgentRosterException(
            path
                + ": no such file on the classpath, but qits.agents.roster-projects names project "
                + project);
      }
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new UncheckedIOException("failed to read classpath resource " + path, e);
    }
  }

  /**
   * One project's roster file, parsed and validated.
   *
   * @param project the project's slug, which names the file
   * @param content the file's text
   * @throws InvalidAgentRosterException naming the file and the field of the first rule broken
   */
  public static AgentRoster parse(String project, String content) {
    String file = path(project);
    Object root;
    try {
      LoaderOptions options = new LoaderOptions();
      options.setAllowDuplicateKeys(false);
      root = new Yaml(new SafeConstructor(options)).load(content);
    } catch (YAMLException e) {
      throw new InvalidAgentRosterException(file + ": not valid YAML: " + e.getMessage());
    }
    if (root == null) {
      root = Map.of();
    }
    if (!(root instanceof Map<?, ?> top)) {
      throw new InvalidAgentRosterException(file + ": the document must be a mapping");
    }
    requireKnownKeys(file, top, TOP_KEYS);
    Object list = top.get("agents");
    if (!(list instanceof List<?> entries)) {
      throw new InvalidAgentRosterException(
          file
              + ": field agents must be a list of agents"
              + (list == null ? ", and it is missing" : ", not " + kind(list)));
    }
    List<Agent> agents = new ArrayList<>();
    for (int i = 0; i < entries.size(); i++) {
      agents.add(agent(file + ", agents[" + i + "]", entries.get(i)));
    }
    AgentRoster roster = new AgentRoster(project, agents);
    try {
      return AgentRosters.validate(roster);
    } catch (InvalidAgentRosterException broken) {
      throw new InvalidAgentRosterException(file + ": " + broken.getMessage());
    }
  }

  private static Agent agent(String where, Object entry) {
    if (!(entry instanceof Map<?, ?> fields)) {
      throw new InvalidAgentRosterException(
          where + ": must be a mapping of fields, not " + kind(entry));
    }
    requireKnownKeys(where, fields, AGENT_KEYS);
    return new Agent(
        string(where, fields, "name"),
        string(where, fields, "description"),
        string(where, fields, "brief"),
        string(where, fields, "recoveryPrompt"),
        Optional.ofNullable(string(where, fields, "model")),
        Optional.ofNullable(string(where, fields, "effort")),
        strings(where, fields, "disabledPlugins"));
  }

  private static void requireKnownKeys(String where, Map<?, ?> map, Set<String> known) {
    for (Object key : map.keySet()) {
      if (!(key instanceof String name) || !known.contains(name)) {
        throw new InvalidAgentRosterException(
            where
                + ": unknown field "
                + key
                + "; the fields are "
                + known.stream().sorted().toList());
      }
    }
  }

  /** The string value, or null when the key is absent or empty. Any other type throws. */
  private static String string(String where, Map<?, ?> fields, String field) {
    Object value = fields.get(field);
    if (value == null || value instanceof String) {
      return (String) value;
    }
    throw new InvalidAgentRosterException(
        where + ": field " + field + " must be a string, not " + kind(value) + " (" + value
            + "); quote it");
  }

  private static List<String> strings(String where, Map<?, ?> fields, String field) {
    Object value = fields.get(field);
    if (value == null) {
      return List.of();
    }
    if (!(value instanceof List<?> items)) {
      throw new InvalidAgentRosterException(
          where + ": field " + field + " must be a list of strings, not " + kind(value));
    }
    List<String> out = new ArrayList<>();
    for (int i = 0; i < items.size(); i++) {
      Object item = items.get(i);
      if (item != null && !(item instanceof String)) {
        throw new InvalidAgentRosterException(
            where + ": field " + field + "[" + i + "] must be a string, not " + kind(item));
      }
      out.add((String) item);
    }
    return out;
  }

  private static String kind(Object value) {
    if (value == null) {
      return "nothing";
    }
    if (value instanceof Map<?, ?>) {
      return "a mapping";
    }
    if (value instanceof List<?>) {
      return "a list";
    }
    return value.getClass().getSimpleName().toLowerCase(Locale.ROOT);
  }
}
