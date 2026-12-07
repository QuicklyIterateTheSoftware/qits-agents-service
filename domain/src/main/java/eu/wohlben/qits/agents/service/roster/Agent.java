package eu.wohlben.qits.agents.service.roster;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

/**
 * One long-running agent a project declares in its roster file. qits-agents-service keeps one agent
 * running per entry and restarts it whenever {@link AgentRosterDocument#hash(Agent)} changes.
 *
 * <p>Construction never validates; {@link AgentRosters#validate} does, so a file and a test are
 * judged by the same rules. It only maps a {@code null} model or effort to {@link
 * Optional#empty()} and a {@code null} plugin list to an empty one, and snapshots the list (keeping
 * any {@code null} in it for validation to name).
 *
 * @param name unique within the roster; matches {@link AgentRosters#NAME}
 * @param description one line shown wherever the agent is listed: 1..200 characters
 * @param brief standing instructions, appended to the harness system prompt; never blank
 * @param recoveryPrompt the turn the agent gets when a new version of its entry restarts it
 * @param model the model to run; empty leaves the choice to the platform
 * @param effort the reasoning effort to run at; empty leaves the choice to the platform
 * @param disabledPlugins the Claude Code plugins the agent runs without, as {@code
 *     <plugin>@<marketplace>} ids; order carries no meaning, the canonical document sorts them
 */
public record Agent(
    String name,
    String description,
    String brief,
    String recoveryPrompt,
    Optional<String> model,
    Optional<String> effort,
    List<String> disabledPlugins) {

  public Agent {
    model = model == null ? Optional.empty() : model;
    effort = effort == null ? Optional.empty() : effort;
    disabledPlugins =
        disabledPlugins == null
            ? List.of()
            : Collections.unmodifiableList(new ArrayList<>(disabledPlugins));
  }

  /** A builder with every field unset; {@link Builder#build()} never throws. */
  public static Builder builder() {
    return new Builder();
  }

  /** Mutable builder for {@link Agent}, the convenient way for a test to write one. */
  public static final class Builder {
    private String name;
    private String description;
    private String brief;
    private String recoveryPrompt;
    private String model;
    private String effort;
    private List<String> disabledPlugins = List.of();

    private Builder() {}

    public Builder name(String name) {
      this.name = name;
      return this;
    }

    public Builder description(String description) {
      this.description = description;
      return this;
    }

    public Builder brief(String brief) {
      this.brief = brief;
      return this;
    }

    public Builder recoveryPrompt(String recoveryPrompt) {
      this.recoveryPrompt = recoveryPrompt;
      return this;
    }

    public Builder model(String model) {
      this.model = model;
      return this;
    }

    public Builder effort(String effort) {
      this.effort = effort;
      return this;
    }

    /** The plugins the agent runs without, as {@code <plugin>@<marketplace>} ids. */
    public Builder disabledPlugins(List<String> disabledPlugins) {
      this.disabledPlugins = disabledPlugins;
      return this;
    }

    /** As {@link #disabledPlugins(List)}. */
    public Builder disabledPlugins(String... disabledPlugins) {
      return disabledPlugins(disabledPlugins == null ? null : Arrays.asList(disabledPlugins));
    }

    public Agent build() {
      return new Agent(
          name,
          description,
          brief,
          recoveryPrompt,
          Optional.ofNullable(model),
          Optional.ofNullable(effort),
          disabledPlugins);
    }
  }
}
