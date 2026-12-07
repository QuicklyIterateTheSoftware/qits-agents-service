package eu.wohlben.qits.agents.service.roster;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class AgentRostersTest {

  private static AgentRoster roster(String project, Agent... agents) {
    return new AgentRoster(project, agents == null ? null : Arrays.asList(agents));
  }

  private static Agent.Builder valid() {
    return Agent.builder()
        .name("developer")
        .description("Keeps the estate tidy")
        .brief("Be tidy.")
        .recoveryPrompt("Resume.");
  }

  private static InvalidAgentRosterException refuse(UnaryOperator<Agent.Builder> change) {
    return assertThrows(
        InvalidAgentRosterException.class,
        () -> AgentRosters.validate(roster("qits", change.apply(valid()).build())));
  }

  private static InvalidAgentRosterException refuse(AgentRoster roster) {
    return assertThrows(InvalidAgentRosterException.class, () -> AgentRosters.validate(roster));
  }

  private static void assertNames(InvalidAgentRosterException e, String... parts) {
    for (String part : parts) {
      assertTrue(
          e.getMessage().contains(part), () -> "'" + e.getMessage() + "' should name " + part);
    }
  }

  @Test
  void acceptsValidRoster() {
    AgentRoster r =
        roster("qits", valid().build(), valid().name("reviewer").model("opus").effort("high").build());
    assertSame(r, AgentRosters.validate(r));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "Qits", "1qits", "qi ts", "q_its"})
  void refusesBadProject(String project) {
    assertNames(refuse(roster(project, valid().build())), "project");
  }

  @Test
  void refusesNullAndOverlongProject() {
    assertNames(refuse(roster(null, valid().build())), "project");
    assertNames(refuse(roster("q" + "x".repeat(63), valid().build())), "project");
    AgentRosters.validate(roster("q" + "x".repeat(62), valid().build()));
  }

  @Test
  void refusesMissingOrEmptyAgents() {
    assertNames(refuse(roster("qits")), "qits", "agents");
    assertNames(refuse(roster("qits", (Agent[]) null)), "qits", "agents");
  }

  @Test
  void refusesNullAgent() {
    assertNames(refuse(roster("qits", valid().build(), null)), "qits", "agents[1]");
  }

  @Test
  void refusesBadNames() {
    assertNames(refuse(b -> b.name("Dev")), "qits", "name", "Dev");
    assertNames(refuse(b -> b.name("1dev")), "name", "1dev");
    assertNames(refuse(b -> b.name("d" + "x".repeat(32))), "name");
    assertNames(refuse(b -> b.name(null)), "name");
    AgentRosters.validate(roster("qits", valid().name("d" + "x".repeat(31)).build()));
  }

  @Test
  void refusesDuplicateNames() {
    assertNames(
        refuse(roster("qits", valid().build(), valid().build())), "qits", "developer", "name");
  }

  @Test
  void refusesBadDescriptions() {
    assertNames(refuse(b -> b.description("")), "qits", "developer", "description");
    assertNames(refuse(b -> b.description(null)), "description");
    assertNames(refuse(b -> b.description("x".repeat(201))), "description");
    assertNames(refuse(b -> b.description("two\nlines")), "description");
    assertNames(refuse(b -> b.description("two\rlines")), "description");
    AgentRosters.validate(roster("qits", valid().description("x".repeat(200)).build()));
  }

  @Test
  void refusesBlankBriefAndRecoveryPrompt() {
    assertNames(refuse(b -> b.brief(" \n")), "developer", "brief");
    assertNames(refuse(b -> b.brief(null)), "brief");
    assertNames(refuse(b -> b.recoveryPrompt("")), "developer", "recoveryPrompt");
    assertNames(refuse(b -> b.recoveryPrompt(null)), "recoveryPrompt");
  }

  @Test
  void refusesBlankModelAndEffort() {
    assertNames(refuse(b -> b.model(" ")), "developer", "model");
    assertNames(refuse(b -> b.effort("")), "developer", "effort");
  }

  @Test
  void acceptsDisabledPlugins() {
    AgentRoster r =
        roster(
            "qits",
            valid()
                .disabledPlugins(
                    "jdtls-lsp@claude-plugins-official", "typescript-lsp@claude-plugins-official")
                .build());
    assertSame(r, AgentRosters.validate(r));
  }

  @Test
  void refusesBadDisabledPlugins() {
    assertNames(
        refuse(b -> b.disabledPlugins("jdtls-lsp")), "developer", "disabledPlugins[0]", "jdtls-lsp");
    assertNames(refuse(b -> b.disabledPlugins("a@m", " ")), "developer", "disabledPlugins[1]");
    assertNames(
        refuse(b -> b.disabledPlugins("Upper@claude-plugins-official")),
        "developer",
        "disabledPlugins[0]");
    assertNames(
        refuse(b -> b.disabledPlugins(Arrays.asList("a@m", null))),
        "developer",
        "disabledPlugins[1]",
        "null");
    assertNames(
        refuse(b -> b.disabledPlugins("a@m", "a@m")), "developer", "disabledPlugins", "twice");
  }
}
