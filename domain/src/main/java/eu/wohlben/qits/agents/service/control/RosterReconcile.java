package eu.wohlben.qits.agents.service.control;

import eu.wohlben.qits.agents.service.entity.ProjectAgent;
import eu.wohlben.qits.agents.service.roster.Agent;
import eu.wohlben.qits.agents.service.roster.AgentRoster;
import eu.wohlben.qits.agents.service.roster.AgentRosterDocument;
import eu.wohlben.qits.agents.service.roster.AgentRosters;
import eu.wohlben.qits.agents.service.roster.InvalidAgentRosterException;
import eu.wohlben.qits.agents.service.roster.RosterFiles;
import io.quarkus.runtime.StartupEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * <b>The roster files on this service's classpath, made rows.</b> Each project named in {@code
 * qits.agents.roster-projects} has its file {@code agents/<project>.yml} ({@link RosterFiles}). The
 * files are read and validated at boot. A missing or broken file throws {@link
 * InvalidAgentRosterException} out of {@link #onStart}, so the process does not start and never
 * deploys.
 *
 * <p>For each roster: the project's id from qits-projects by slug ({@link ProjectDirectory}; an
 * unknown slug is a WARN and the roster is skipped), then every declared agent through {@link
 * Agents#declare} — insert at generation 1; an equal hash writes nothing; a moved hash, or a
 * RETIRED agent declared again, is generation + 1 with a RECOVERY turn — and every RUNNING agent
 * the roster no longer declares RETIRED. Each agent's token is commissioned when its row holds
 * none, and a RETIRED agent's token is revoked; both calls to qits-idp happen outside the row's
 * transaction, and a failed one is retried by the next run.
 *
 * <p><b>The Git refs</b> (qits-2705): a commission states the refs the agent's open claims grant
 * ({@link AgentGitRefs}), and every run then replaces the list of every other RUNNING agent holding
 * a token with its current one ({@link GitRefSync}) — the backfill for tokens commissioned before
 * the refs followed the claims, and the retry of a replace an assignment could not make. Nothing is
 * stored about it: qits-idp's replace is idempotent, and a run every ten minutes asks it once per
 * agent. A refused replace makes the run incomplete.
 *
 * <p><b>Claims of closed items</b> (qits-2718): before the refs are stated, {@link
 * ClaimClosures#settle} releases every open claim whose item the evaluation ledger last saw closed,
 * and gives back one a closure released whose item it last saw reopened — the backfill for claims
 * older than the closure listener, and the net for an event it missed. The replace that follows
 * then narrows or widens the token in the same run.
 *
 * <p><b>Idempotent</b>: a second run over the same rosters writes nothing at all. That is what lets
 * {@code RosterReconcileTrigger} re-run it periodically, healing a boot that could not reach
 * qits-projects or qits-idp. {@code qits.agents.roster-reconcile-at-boot} turns the boot run off
 * ({@code %test}, where suites call {@link #reconcile(List)} with rosters of their own); the
 * validation still runs.
 */
@ApplicationScoped
public class RosterReconcile {

  private static final Logger LOG = Logger.getLogger(RosterReconcile.class);

  @Inject Agents agents;

  @Inject ProjectDirectory directory;

  @Inject AgentCredentials credentials;

  @Inject GitRefSync gitRefs;

  @Inject ClaimClosures closures;

  @ConfigProperty(name = "qits.agents.roster-reconcile-at-boot")
  boolean atBoot;

  /** The projects whose roster file this service carries; each names {@code agents/<slug>.yml}. */
  @ConfigProperty(name = "qits.agents.roster-projects")
  List<String> rosterProjects;

  /** What one run did: how many rosters it applied, and whether any part has to be retried. */
  public record Outcome(int applied, int skipped, boolean complete) {}

  /**
   * Reads and validates every roster file, failing the boot on a missing or broken one, then
   * reconciles when switched on.
   */
  void onStart(@Observes StartupEvent start) {
    List<AgentRoster> rosters = declared();
    LOG.infof(
        "agent rosters on the classpath: %s",
        rosters.stream().map(AgentRoster::project).sorted().toList());
    if (atBoot) {
      reconcile(rosters);
    }
  }

  /**
   * The roster of every project in {@code qits.agents.roster-projects}, read from this service's
   * classpath and validated.
   *
   * @throws InvalidAgentRosterException naming the file and the first rule it breaks
   */
  public List<AgentRoster> declared() {
    return RosterFiles.load(Thread.currentThread().getContextClassLoader(), rosterProjects);
  }

  /** Reconciles the roster files on this service's classpath. */
  public Outcome reconcile() {
    return reconcile(declared());
  }

  /**
   * Reconciles the given rosters: the entry point a suite drives. Each roster is validated first,
   * so a broken one changes nothing.
   *
   * @throws InvalidAgentRosterException naming the first rule a roster breaks
   */
  public Outcome reconcile(List<AgentRoster> rosters) {
    rosters.forEach(AgentRosters::validate);
    if (rosters.isEmpty()) {
      return new Outcome(0, 0, true);
    }
    Map<String, UUID> projects;
    try {
      projects = directory.projectsBySlug();
    } catch (ProjectDirectory.Unavailable unavailable) {
      LOG.warnf(
          "the agent rosters are not reconciled: qits-projects cannot be asked (%s); the next run"
              + " retries",
          unavailable.getMessage());
      return new Outcome(0, rosters.size(), false);
    }
    int applied = 0;
    int skipped = 0;
    boolean complete = true;
    for (AgentRoster roster : rosters) {
      UUID projectId = projects.get(roster.project());
      if (projectId == null) {
        LOG.warnf(
            "the agent roster of project %s is skipped: qits-projects knows no such project",
            roster.project());
        skipped++;
        continue;
      }
      complete &= apply(roster, projectId);
      applied++;
    }
    return new Outcome(applied, skipped, complete);
  }

  /** One roster of a known project; false when a token call has to be retried. */
  private boolean apply(AgentRoster roster, UUID projectId) {
    String slug = roster.project();
    boolean complete = true;
    Set<UUID> commissioned = new HashSet<>();
    for (Agent declaration : roster.agents()) {
      String hash = AgentRosterDocument.hash(declaration);
      Agents.Declaration declared;
      try {
        declared = agents.declare(projectId, slug, declaration, hash);
      } catch (RuntimeException failed) {
        LOG.warnf(
            failed,
            "agent %s/%s could not be reconciled; the next run retries",
            slug,
            declaration.name());
        complete = false;
        continue;
      }
      if (declared.needsToken()) {
        boolean issued = commission(declared.agentId(), slug, declaration.name(), projectId);
        if (issued) {
          commissioned.add(declared.agentId());
        }
        complete &= issued;
      }
    }
    Set<String> names =
        roster.agents().stream().map(Agent::name).collect(Collectors.toSet());
    agents.retireUndeclared(projectId, names);
    for (ProjectAgent retired : agents.retiredHoldingTokens(projectId)) {
      if (credentials.revoke(retired.tokenId)) {
        agents.clearToken(retired.id, retired.tokenId);
        LOG.infof("agent %s/%s: token %s revoked", slug, retired.name, retired.tokenId);
      } else {
        complete = false;
      }
    }
    // Claims on items that closed or reopened since (qits-2718), before the refs are stated.
    try {
      int settled = closures.settle(projectId);
      if (settled > 0) {
        LOG.infof("project %s: %d claims follow their items' status", slug, settled);
      }
    } catch (RuntimeException failed) {
      LOG.warnf(
          failed, "project %s: the claims of closed items are not settled; the next run retries", slug);
      complete = false;
    }
    // A token commissioned above already states its refs.
    complete &=
        gitRefs.replace(
            agents.gitScopes(projectId).stream()
                .filter(scope -> !commissioned.contains(scope.agentId()))
                .toList());
    return complete;
  }

  private boolean commission(UUID agentId, String slug, String name, UUID projectId) {
    String contextId = slug + "-" + name;
    try {
      AgentCredentials.Issued issued =
          credentials.commission(contextId, projectId, agents.gitRefs(agentId));
      agents.storeToken(agentId, issued);
      LOG.infof(
          "agent %s/%s: token %s commissioned as %s", slug, name, issued.tokenId(), issued.subject());
      return true;
    } catch (AgentCredentials.Refused refused) {
      LOG.warnf(
          "agent %s/%s has no token: %s; the next run retries", slug, name, refused.getMessage());
      return false;
    }
  }
}
