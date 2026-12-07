package eu.wohlben.qits.agents.service.roster;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class AgentTest {

  @Test
  void builderLeavesOptionalsEmpty() {
    Agent agent = Agent.builder().name("developer").description("d").brief("b").recoveryPrompt("r").build();
    assertEquals("developer", agent.name());
    assertEquals(Optional.empty(), agent.model());
    assertEquals(Optional.empty(), agent.effort());
    assertEquals(List.of(), agent.disabledPlugins());
    assertEquals(
        List.of(), new Agent("dev", "d", "b", "r", null, null, null).disabledPlugins());
  }

  @Test
  void disabledPluginsAreSnapshotted() {
    List<String> plugins = new ArrayList<>(List.of("a@m"));
    Agent agent =
        Agent.builder()
            .name("developer")
            .description("d")
            .brief("b")
            .recoveryPrompt("r")
            .disabledPlugins(plugins)
            .build();
    plugins.add("b@m");
    assertEquals(List.of("a@m"), agent.disabledPlugins());
  }

  @Test
  void builderKeepsExplicitValues() {
    Agent agent =
        Agent.builder()
            .name("reviewer")
            .description("d")
            .brief("b")
            .recoveryPrompt("r")
            .model("opus")
            .effort("high")
            .build();
    assertEquals("reviewer", agent.name());
    assertEquals("d", agent.description());
    assertEquals("b", agent.brief());
    assertEquals("r", agent.recoveryPrompt());
    assertEquals(Optional.of("opus"), agent.model());
    assertEquals(Optional.of("high"), agent.effort());
  }

  @Test
  void buildDoesNotValidateOrThrowOnMissingFields() {
    Agent agent = assertDoesNotThrow(() -> Agent.builder().build());
    assertNull(agent.name(), "a name has no default; the file must state it");
    assertNull(agent.description());
  }

  @Test
  void nullOptionalsBecomeEmpty() {
    Agent agent = new Agent("dev", "d", "b", "r", null, null, List.of());
    assertEquals(Optional.empty(), agent.model());
    assertEquals(Optional.empty(), agent.effort());
  }

  @Test
  void recordsWithEqualValuesAreEqual() {
    Agent a = Agent.builder().name("developer").description("d").brief("b").recoveryPrompt("r").build();
    Agent b =
        new Agent("developer", "d", "b", "r", Optional.empty(), Optional.empty(), List.of());
    assertEquals(a, b);
    assertEquals(a.hashCode(), b.hashCode());
  }
}
