package eu.wohlben.qits.agents.service.roster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

class AgentRosterDocumentTest {

  private static final Agent REVIEWER =
      Agent.builder()
          .name("reviewer")
          .description("Reviews changes")
          .brief("Review.")
          .recoveryPrompt("Resume review.")
          .model("opus")
          .effort("high")
          .build();
  private static final Agent DEVELOPER =
      Agent.builder()
          .name("developer")
          .description("Writes code")
          .brief("Code.")
          .recoveryPrompt("Resume coding.")
          .build();

  private static AgentRoster roster(Agent... agents) {
    return new AgentRoster("qits", List.of(agents));
  }

  private static Agent.Builder developer() {
    return Agent.builder().name("developer");
  }

  @Test
  void rendersCanonicalRoster() {
    assertEquals(
        "{\"agents\":["
            + "{\"brief\":\"Code.\",\"description\":\"Writes code\",\"name\":\"developer\","
            + "\"recoveryPrompt\":\"Resume coding.\"},"
            + "{\"brief\":\"Review.\",\"description\":\"Reviews changes\",\"effort\":\"high\","
            + "\"model\":\"opus\",\"name\":\"reviewer\",\"recoveryPrompt\":\"Resume review.\"}"
            + "],\"project\":\"qits\",\"version\":1}",
        AgentRosterDocument.render(roster(REVIEWER, DEVELOPER)));
  }

  @Test
  void escapesPerRfc8259() {
    Agent agent =
        developer()
            .description("d")
            .brief("q\" b\\ n\n t\t c\u0001 r\r ué/")
            .recoveryPrompt("r")
            .build();
    assertEquals(
        "{\"brief\":\"q\\\" b\\\\ n\\n t\\t c\\u0001 r\\r ué/\",\"description\":\"d\","
            + "\"name\":\"developer\",\"recoveryPrompt\":\"r\"}",
        AgentRosterDocument.renderAgent(agent));
    assertTrue(
        AgentRosterDocument.renderAgent(
                developer().description("d").brief("\u001f").recoveryPrompt("r").build())
            .contains("\\u001f"));
  }

  @Test
  void hashIsDeterministicLowercaseHex() {
    String hash = AgentRosterDocument.hash(DEVELOPER);
    assertTrue(hash.matches("[0-9a-f]{64}"), hash);
    Agent copy =
        new Agent(
            DEVELOPER.name(),
            DEVELOPER.description(),
            DEVELOPER.brief(),
            DEVELOPER.recoveryPrompt(),
            DEVELOPER.model(),
            DEVELOPER.effort(),
            DEVELOPER.disabledPlugins());
    assertEquals(hash, AgentRosterDocument.hash(copy));
    assertEquals(hash, AgentRosterDocument.hash(roster(REVIEWER, DEVELOPER), "developer"));
  }

  @Test
  void changingOneAgentChangesOnlyItsHash() {
    Agent changed =
        Agent.builder()
            .name("reviewer")
            .description("Reviews changes")
            .brief("Review harder.")
            .recoveryPrompt("Resume review.")
            .model("opus")
            .effort("high")
            .build();
    AgentRoster before = roster(DEVELOPER, REVIEWER);
    AgentRoster after = roster(DEVELOPER, changed);
    assertEquals(
        AgentRosterDocument.hash(before, "developer"), AgentRosterDocument.hash(after, "developer"));
    assertNotEquals(
        AgentRosterDocument.hash(before, "reviewer"), AgentRosterDocument.hash(after, "reviewer"));
  }

  @Test
  void rendersDisabledPluginsSortedBetweenDescriptionAndEffort() {
    Agent agent =
        developer()
            .description("d")
            .brief("b")
            .recoveryPrompt("r")
            .effort("high")
            .disabledPlugins(
                "typescript-lsp@claude-plugins-official", "jdtls-lsp@claude-plugins-official")
            .build();
    assertEquals(
        "{\"brief\":\"b\",\"description\":\"d\",\"disabledPlugins\":["
            + "\"jdtls-lsp@claude-plugins-official\",\"typescript-lsp@claude-plugins-official\"],"
            + "\"effort\":\"high\",\"name\":\"developer\",\"recoveryPrompt\":\"r\"}",
        AgentRosterDocument.renderAgent(agent));
    Agent reordered =
        developer()
            .description("d")
            .brief("b")
            .recoveryPrompt("r")
            .effort("high")
            .disabledPlugins(
                "jdtls-lsp@claude-plugins-official", "typescript-lsp@claude-plugins-official")
            .build();
    assertEquals(AgentRosterDocument.hash(agent), AgentRosterDocument.hash(reordered));
  }

  @Test
  void noDisabledPluginsKeepsTheHash() {
    Agent empty =
        developer()
            .description("Writes code")
            .brief("Code.")
            .recoveryPrompt("Resume coding.")
            .disabledPlugins(List.of())
            .build();
    assertEquals(
        AgentRosterDocument.renderAgent(DEVELOPER), AgentRosterDocument.renderAgent(empty));
    Agent disabling =
        developer()
            .description("Writes code")
            .brief("Code.")
            .recoveryPrompt("Resume coding.")
            .disabledPlugins("jdtls-lsp@claude-plugins-official")
            .build();
    assertNotEquals(AgentRosterDocument.hash(DEVELOPER), AgentRosterDocument.hash(disabling));
  }

  @Test
  void hashOfMissingAgentThrows() {
    assertThrows(
        IllegalArgumentException.class,
        () -> AgentRosterDocument.hash(roster(DEVELOPER), "missing"));
  }
}
