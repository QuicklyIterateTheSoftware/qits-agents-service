package eu.wohlben.qits.agents.service.roster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The roster file reader: what it accepts, and that it refuses everything it does not know. */
class RosterFilesTest {

  private static final String VALID =
      """
      agents:
        - name: developer
          description: Writes code.
          brief: |-
            Code.

            Then test.
          recoveryPrompt: Resume.
          model: opus
          effort: high
          disabledPlugins:
            - jdtls-lsp@claude-plugins-official
        - name: reviewer
          description: Reviews.
          brief: Review.
          recoveryPrompt: Resume review.
      """;

  private static InvalidAgentRosterException refuse(String content) {
    return assertThrows(InvalidAgentRosterException.class, () -> RosterFiles.parse("qits", content));
  }

  private static void assertNames(InvalidAgentRosterException e, String... parts) {
    for (String part : parts) {
      assertTrue(
          e.getMessage().contains(part), () -> "'" + e.getMessage() + "' should name " + part);
    }
  }

  @Test
  void readsEveryField() {
    AgentRoster roster = RosterFiles.parse("qits", VALID);

    assertEquals("qits", roster.project());
    Agent developer = roster.agents().get(0);
    assertEquals("developer", developer.name());
    assertEquals("Writes code.", developer.description());
    assertEquals("Code.\n\nThen test.", developer.brief(), "|- keeps no final newline");
    assertEquals("Resume.", developer.recoveryPrompt());
    assertEquals(Optional.of("opus"), developer.model());
    assertEquals(Optional.of("high"), developer.effort());
    assertEquals(List.of("jdtls-lsp@claude-plugins-official"), developer.disabledPlugins());
    Agent reviewer = roster.agents().get(1);
    assertEquals(Optional.empty(), reviewer.model());
    assertEquals(Optional.empty(), reviewer.effort());
    assertEquals(List.of(), reviewer.disabledPlugins());
  }

  @Test
  void refusesAnUnknownAgentKey() {
    assertNames(
        refuse(VALID.replace("    disabledPlugins:", "    disabledPlugin:")),
        "agents/qits.yml",
        "agents[0]",
        "disabledPlugin");
  }

  @Test
  void refusesAnUnknownTopLevelKey() {
    assertNames(refuse(VALID + "project: qits\n"), "agents/qits.yml", "project");
  }

  @Test
  void refusesANonStringScalar() {
    assertNames(
        refuse(VALID.replace("model: opus", "model: 5")), "agents/qits.yml", "agents[0]", "model");
    assertNames(
        refuse(VALID.replace("effort: high", "effort: true")),
        "agents/qits.yml",
        "agents[0]",
        "effort");
    assertNames(
        refuse(VALID.replace("description: Reviews.", "description: [a, b]")),
        "agents/qits.yml",
        "agents[1]",
        "description");
    assertNames(
        refuse(VALID.replace("- jdtls-lsp@claude-plugins-official", "- 7")),
        "agents/qits.yml",
        "disabledPlugins[0]");
    assertNames(
        refuse(VALID.replace("    disabledPlugins:\n      - jdtls-lsp@claude-plugins-official\n",
            "    disabledPlugins: jdtls-lsp@claude-plugins-official\n")),
        "agents/qits.yml",
        "disabledPlugins");
  }

  @Test
  void refusesAMissingAgentsList() {
    assertNames(refuse(""), "agents/qits.yml", "agents");
    assertNames(refuse("agents: developer\n"), "agents/qits.yml", "agents");
    assertNames(refuse("- developer\n"), "agents/qits.yml", "mapping");
    assertNames(refuse("agents:\n  - developer\n"), "agents/qits.yml", "agents[0]", "mapping");
  }

  @Test
  void refusesARepeatedKey() {
    assertNames(
        refuse(VALID.replace("model: opus", "model: opus\n    model: sonnet")), "agents/qits.yml");
  }

  @Test
  void refusesAMissingNameWithTheFileAndTheField() {
    assertNames(
        refuse(VALID.replace("  - name: developer\n    description", "  - description")),
        "agents/qits.yml",
        "agents[0]",
        "name");
  }

  @Test
  void appliesTheRosterRules() {
    assertNames(
        refuse(VALID.replace("name: reviewer", "name: developer")),
        "agents/qits.yml",
        "developer",
        "twice");
    assertNames(
        refuse(VALID.replace("recoveryPrompt: Resume.\n", "recoveryPrompt: \" \"\n")),
        "agents/qits.yml",
        "recoveryPrompt");
  }

  @Test
  void refusesAMissingNamedFile() {
    assertNames(
        assertThrows(
            InvalidAgentRosterException.class,
            () -> RosterFiles.load(getClass().getClassLoader(), List.of("qits", "nowhere"))),
        "agents/nowhere.yml",
        "qits.agents.roster-projects");
  }

  @Test
  void refusesAProjectNamedTwiceOrNoSlug() {
    ClassLoader cl = getClass().getClassLoader();
    assertNames(
        assertThrows(
            InvalidAgentRosterException.class, () -> RosterFiles.load(cl, List.of("qits", "qits"))),
        "qits",
        "twice");
    assertNames(
        assertThrows(
            InvalidAgentRosterException.class, () -> RosterFiles.load(cl, List.of("../qits"))),
        "../qits");
  }

  @Test
  void loadsTheNamedFilesInOrder() {
    List<AgentRoster> rosters = RosterFiles.load(getClass().getClassLoader(), List.of("qits"));
    assertEquals(List.of("qits"), rosters.stream().map(AgentRoster::project).toList());
  }
}
