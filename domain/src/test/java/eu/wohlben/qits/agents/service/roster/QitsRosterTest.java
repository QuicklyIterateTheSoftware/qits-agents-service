package eu.wohlben.qits.agents.service.roster;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The qits project's own roster file, {@code agents/qits.yml}. */
class QitsRosterTest {

  private static AgentRoster qits() {
    return RosterFiles.load(QitsRosterTest.class.getClassLoader(), List.of("qits")).get(0);
  }

  @Test
  void validates() {
    AgentRosters.validate(qits());
  }

  @Test
  void declaresExactlyDeveloper() {
    assertEquals(List.of("developer"), qits().agents().stream().map(Agent::name).toList());
  }

  @Test
  void developerRunsWithoutTheLanguageServerPlugins() {
    assertEquals(
        List.of(
            "jdtls-lsp@claude-plugins-official",
            "typescript-lsp@claude-plugins-official",
            "gopls-lsp@claude-plugins-official"),
        qits().agents().get(0).disabledPlugins());
  }

  /**
   * The live hash of the developer agent. A later edit of its entry (a prompt, a plugin) updates
   * this literal and {@code qits-roster.json} in the same commit, and that commit restarts the
   * agent when it deploys. Any other change to this value means the file no longer says what the
   * agent runs with: fix the file, never the literal.
   */
  @Test
  void developerHashIsTheLiveOne() {
    assertEquals(
        "0ff9f27d15674e42813e8afad139c375186d0b7aa745c787812e2de2647d681e",
        AgentRosterDocument.hash(qits(), "developer"));
  }
}
