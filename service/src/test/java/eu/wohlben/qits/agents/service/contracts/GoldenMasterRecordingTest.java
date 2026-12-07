package eu.wohlben.qits.agents.service.contracts;

import static io.restassured.RestAssured.given;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import eu.wohlben.qits.agents.service.api.Roles;
import eu.wohlben.qits.agents.service.support.ContractCallers;
import eu.wohlben.qits.agents.service.support.Fixtures;
import io.quarkus.test.junit.QuarkusTest;
import io.restassured.response.Response;
import jakarta.inject.Inject;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * <b>Records qits-agents' provider golden masters</b> — {@code golden-masters/} at the repository
 * root, the source of {@code eu.wohlben.qits:qits-agents-golden-masters}.
 *
 * <p>For each (state, operation) pair in {@link #INTERACTIONS} it runs the state ({@link
 * ProviderStates}), calls the operation, freezes ids and instants ({@link Freezer}) and renders
 * {@code golden-masters/<state-slug>/<operationId>.json}; then {@code golden-masters/index.json}
 * (format version 1). A 204 records no file ({@code "file": null}).
 *
 * <p><b>Two callers.</b> An operator interaction calls as the operator holding {@code qits:admin}
 * ({@link ContractCallers#caller}); a self interaction sends the state's {@code authorization} —
 * the agent's own credential, which {@value ProviderStates#A_RUNNING_AGENT_CALLING_AS_ITSELF}
 * grants — and records it as the index's {@code headers: {Authorization: "{authorization}"}}, so a
 * consumer's pact sends the bearer the state hands it. Every runner door and {@code GET /me} is
 * recorded for the self-caller; qits-2519's daemon pins those.
 *
 * <p>The release gate fails any operation of {@code docs/openapi.yml} this table does not cover, so
 * a new door joins it in the same commit.
 *
 * <p>It <b>compares by default</b> and fails with a unified diff per differing file, including a
 * committed {@code .json} no interaction produces any more; {@code -Dgolden.update=true} rewrites.
 */
@QuarkusTest
class GoldenMasterRecordingTest {

  static final int FORMAT_VERSION = 1;

  static final String PROVIDER = "qits-agents";

  static final String API = "/agents/api";

  static final String AGENT = API + "/projects/{project}/agents/{name}";

  /**
   * One recorded interaction; {@code body} is the JSON request body sent, or null for none, and
   * {@code self} whether it calls with the state's {@code authorization} (the agent itself) rather
   * than as the operator.
   */
  record Interaction(
      String state,
      String operationId,
      String method,
      String path,
      String body,
      int status,
      boolean self,
      Map<String, String> query,
      String contentType,
      boolean raw) {

    Interaction(
        String state,
        String operationId,
        String method,
        String path,
        String body,
        int status,
        boolean self,
        Map<String, String> query) {
      this(state, operationId, method, path, body, status, self, query, null, false);
    }

    Interaction(
        String state,
        String operationId,
        String method,
        String path,
        String body,
        int status,
        boolean self) {
      this(state, operationId, method, path, body, status, self, Map.of());
    }

    /**
     * The body is sent as {@code contentType} text, verbatim, rather than as JSON (qits-3212's bundle
     * upload); the index records {@code contentType} and the text as {@code body}.
     */
    Interaction sending(String type) {
      return new Interaction(state, operationId, method, path, body, status, self, query, type, raw);
    }

    /**
     * The answer is bytes, not JSON (qits-3212's bundle): no file is written, the index records
     * {@code "file": null} and the {@link #RAW_HEADERS} as answered, qits-projects' shape.
     */
    Interaction answeringBytes() {
      return new Interaction(state, operationId, method, path, body, status, self, query, contentType, true);
    }
  }

  /** The response headers a raw answer is recorded by. */
  static final List<String> RAW_HEADERS = List.of("Content-Type", "Content-Length");

  private static Interaction operator(
      String operationId, String method, String path, String body, int status) {
    return new Interaction(
        ProviderStates.A_RUNNING_AGENT, operationId, method, path, body, status, false);
  }

  private static Interaction self(
      String operationId, String method, String path, String body, int status) {
    return new Interaction(
        ProviderStates.A_RUNNING_AGENT_CALLING_AS_ITSELF,
        operationId,
        method,
        path,
        body,
        status,
        true);
  }

  static final String REPORT = "{\"generation\":2,\"state\":\"BUSY\",\"sessionId\":\"session-contract\"}";

  /** qits-2521: one task message and one of the overseer's own, as the daemon's scanner sends. */
  static final String USAGE =
      "{\"sessionId\":\"session-contract\",\"messages\":["
          + "{\"messageId\":\"msg_contract_1\",\"workQualifiedId\":\"qits-101\","
          + "\"model\":\"claude-opus-5-5\",\"inputTokens\":12,\"outputTokens\":340,"
          + "\"cacheCreationTokens\":0,\"cacheReadTokens\":51234,"
          + "\"at\":\"2026-11-26T10:00:00Z\"},"
          + "{\"messageId\":\"msg_contract_2\",\"workQualifiedId\":null,"
          + "\"model\":\"claude-opus-5-5\",\"inputTokens\":3,\"outputTokens\":20,"
          + "\"cacheCreationTokens\":100,\"cacheReadTokens\":0,"
          + "\"at\":\"2026-11-26T10:01:00Z\"}]}";

  /** qits-3212: the daemon's answer on a move, the state's own {@code migrationId} expanded. */
  static final String MIGRATION_READY =
      "{\"migrationId\":\"{migrationId}\",\"state\":\"READY\","
          + "\"findings\":[\"no uncommitted work\"],\"sessionId\":\"session-contract\"}";

  static final String MIGRATION_RESTORED =
      "{\"migrationId\":\"{migrationId}\",\"state\":\"RESTORED\"}";

  /** qits-3212: an operator's move to the state's {@code targetId}, forced (it holds no lease). */
  static final String MIGRATION_REQUEST = "{\"targetId\":\"{targetId}\",\"force\":true}";

  static final String MIGRATION = AGENT + "/migration";

  static final List<Interaction> INTERACTIONS =
      List.of(
          operator("listAgents", "GET", API + "/projects/{project}/agents", null, 200),
          operator("getAgent", "GET", AGENT, null, 200),
          operator("listAgentClaims", "GET", AGENT + "/claims", null, 200),
          operator("listAgentTurns", "GET", AGENT + "/turns", null, 200),
          operator(
              "markAgentTurnDelivered", "POST", AGENT + "/turns/{turnId}/delivered", null, 204),
          operator("getAgentLaunch", "GET", AGENT + "/launch", null, 200),
          operator("reportAgent", "PUT", AGENT + "/report", REPORT, 204),
          operator("recordAgentUsage", "POST", AGENT + "/usage", USAGE, 204),
          self("listAgentTurns", "GET", AGENT + "/turns", null, 200),
          self("markAgentTurnDelivered", "POST", AGENT + "/turns/{turnId}/delivered", null, 204),
          self("getAgentLaunch", "GET", AGENT + "/launch", null, 200),
          self("reportAgent", "PUT", AGENT + "/report", REPORT, 204),
          self("recordAgentUsage", "POST", AGENT + "/usage", USAGE, 204),
          self("getMe", "GET", API + "/me", null, 200),
          // qits-2597: the daemon's pact matches `kind` by type, so a WAIT turn's shape stays
          // green; this is what lets it see one.
          new Interaction(
              ProviderStates.A_RUNNING_AGENT_WITH_A_PENDING_WAIT_TURN,
              "listAgentTurns",
              "GET",
              AGENT + "/turns",
              null,
              200,
              false),
          new Interaction(
              ProviderStates.A_RUNNING_AGENT_WITH_A_PENDING_WAIT_TURN_CALLING_AS_ITSELF,
              "listAgentTurns",
              "GET",
              AGENT + "/turns",
              null,
              200,
              true),
          // qits-2521: the evaluation, over a fixed window, so verifiedPerDay never moves.
          new Interaction(
              ProviderStates.AN_EVALUATION_LEDGER,
              "getEvaluation",
              "GET",
              API + "/projects/{project}/evaluation",
              null,
              200,
              false,
              Map.of("since", "2026-11-25T00:00:00Z", "until", "2026-11-25T12:00:00Z")),
          // qits-3212: a move to another target — the operator's request and read, the daemon's
          // launch, upload and READY while it packs, and its download and RESTORED once moved.
          new Interaction(
              ProviderStates.A_RUNNING_AGENT_TO_MIGRATE,
              "requestAgentMigration",
              "POST",
              MIGRATION,
              MIGRATION_REQUEST,
              202,
              false),
          new Interaction(
              ProviderStates.A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION,
              "getAgentMigration",
              "GET",
              MIGRATION,
              null,
              200,
              false),
          new Interaction(
              ProviderStates.A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION_CALLING_AS_ITSELF,
              "getAgentLaunch",
              "GET",
              AGENT + "/launch",
              null,
              200,
              true),
          new Interaction(
                  ProviderStates.A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION_CALLING_AS_ITSELF,
                  "putAgentMigrationBundle",
                  "PUT",
                  MIGRATION + "/bundle",
                  ProviderStates.BUNDLE,
                  204,
                  true)
              .sending("application/octet-stream"),
          new Interaction(
              ProviderStates.A_RUNNING_AGENT_WITH_A_REQUESTED_MIGRATION_CALLING_AS_ITSELF,
              "reportAgentMigration",
              "PUT",
              MIGRATION + "/report",
              MIGRATION_READY,
              200,
              true),
          new Interaction(
                  ProviderStates.A_RUNNING_AGENT_WITH_A_RESTORING_MIGRATION_CALLING_AS_ITSELF,
                  "getAgentMigrationBundle",
                  "GET",
                  MIGRATION + "/bundle",
                  null,
                  200,
                  true)
              .answeringBytes(),
          new Interaction(
              ProviderStates.A_RUNNING_AGENT_WITH_A_RESTORING_MIGRATION_CALLING_AS_ITSELF,
              "reportAgentMigration",
              "PUT",
              MIGRATION + "/report",
              MIGRATION_RESTORED,
              200,
              true));

  private static final ObjectMapper JSON = new ObjectMapper();

  private static final Pattern TEMPLATE_PARAM = Pattern.compile("\\{([^}]+)}");

  @Inject ProviderStates states;

  @BeforeEach
  void quietBus() {
    // A write's event goes nowhere: the recording is about the answer.
    Fixtures.recordEvents();
  }

  /** The {@code Authorization} an interaction sends, already expanded. */
  private static String authorization(Interaction interaction, Map<String, String> params) {
    return interaction.self()
        ? params.get("authorization")
        : ContractCallers.caller(ProviderStates.OPERATOR, Roles.ADMIN);
  }

  @Test
  void goldenMastersMatchTheProvider() throws IOException {
    Path dir = GoldenFiles.repositoryRoot().resolve("golden-masters");
    boolean update = GoldenFiles.updating();
    List<String> failures = new ArrayList<>();
    Set<String> written = new TreeSet<>();
    Map<String, ObjectNode> indexStates = new TreeMap<>();
    Map<String, Map<String, ObjectNode>> indexOperations = new TreeMap<>();
    Map<String, Map<String, String>> committed = committedParams(dir.resolve("index.json"));

    for (Interaction interaction : INTERACTIONS) {
      String slug = ProviderStates.slug(interaction.state());
      ProviderStates.Setup setup = states.setUp(interaction.state());
      Recorded recorded = record(interaction, setup, committed.getOrDefault(slug, Map.of()));
      String file = slug + "/" + interaction.operationId() + ".json";

      ObjectNode state = indexStates.get(slug);
      if (state == null) {
        state = JsonNodeFactory.instance.objectNode();
        state.put("name", interaction.state());
        state.put("slug", slug);
        state.set("params", recorded.params());
        state.set("dependsOn", JsonNodeFactory.instance.arrayNode());
        indexStates.put(slug, state);
      } else if (!state.get("params").equals(recorded.params())) {
        failures.add("State '" + interaction.state() + "' froze to different params per operation");
      }

      ObjectNode operation = JsonNodeFactory.instance.objectNode();
      operation.put("operationId", interaction.operationId());
      operation.put("method", interaction.method());
      operation.put("path", interaction.path());
      if (!interaction.query().isEmpty()) {
        ObjectNode query = operation.putObject("query");
        new TreeMap<>(interaction.query()).forEach(query::put);
      }
      if (interaction.self()) {
        operation.putObject("headers").put("Authorization", "{authorization}");
      }
      if (interaction.body() != null) {
        if (interaction.contentType() != null) {
          operation.put("contentType", interaction.contentType());
          operation.put("body", interaction.body());
        } else {
          operation.set("body", JSON.readTree(interaction.body()));
        }
      }
      operation.put("status", interaction.status());
      if (interaction.raw()) {
        ObjectNode headers = operation.putObject("responseHeaders");
        recorded.headers().forEach(headers::put);
      }
      boolean empty = interaction.status() == 204 || interaction.raw();
      if (empty) {
        operation.putNull("file");
      } else {
        operation.put("file", file);
      }
      ObjectNode frozen = operation.putObject("frozen");
      frozen.set("ids", strings(recorded.freezer().idPaths()));
      frozen.set("instants", strings(recorded.freezer().instantPaths()));
      frozen.set("strings", strings(recorded.freezer().stringPaths()));
      if (interaction.raw()) {
        frozen.set("responseHeaders", strings(List.copyOf(recorded.headers().keySet())));
      }
      frozen.putNull("listFilteredTo");
      if (indexOperations
              .computeIfAbsent(slug, k -> new TreeMap<>())
              .put(interaction.operationId(), operation)
          != null) {
        failures.add("Duplicate interaction " + file);
      }
      if (!empty) {
        written.add(file);
        check(dir.resolve(file), GoldenJson.render(recorded.body()), update, failures);
      }
    }

    ObjectNode index = JsonNodeFactory.instance.objectNode();
    index.put("formatVersion", FORMAT_VERSION);
    index.put("provider", PROVIDER);
    ArrayNode stateArray = index.putArray("states");
    indexStates.forEach(
        (slug, state) -> {
          ArrayNode operations = state.putArray("operations");
          indexOperations.get(slug).values().forEach(operations::add);
          stateArray.add(state);
        });
    written.add("index.json");
    check(dir.resolve("index.json"), GoldenJson.render(index), update, failures);

    for (String stale : committedJson(dir)) {
      if (written.contains(stale)) {
        continue;
      }
      if (update) {
        Files.delete(dir.resolve(stale));
      } else {
        failures.add(
            dir.resolve(stale)
                + " is committed but no interaction records it any more — rerun with"
                + " -Dgolden.update=true to delete it.");
      }
    }
    if (!failures.isEmpty()) {
      throw new AssertionError(String.join("\n\n", failures));
    }
  }

  /**
   * One interaction's frozen answer, its frozen params, what was frozen where, and — for a raw
   * answer — the {@link #RAW_HEADERS} as answered.
   */
  record Recorded(
      JsonNode body, ObjectNode params, Freezer freezer, Map<String, String> headers) {}

  private static Recorded record(
      Interaction interaction, ProviderStates.Setup setup, Map<String, String> committedParams)
      throws IOException {
    Map<String, String> params = setup.params();
    var request =
        given()
            .header("Accept", interaction.raw() ? "application/octet-stream" : "application/json")
            .header("Authorization", authorization(interaction, params))
            .queryParams(interaction.query());
    if (interaction.body() != null && interaction.contentType() != null) {
      request =
          request
              .contentType(interaction.contentType())
              .body(interaction.body().getBytes(StandardCharsets.UTF_8));
    } else if (interaction.body() != null) {
      request = request.contentType("application/json").body(expandBody(interaction.body(), params));
    }
    Response response =
        request.when().request(interaction.method(), expand(interaction.path(), params));
    String raw = response.asString();
    if (response.statusCode() != interaction.status()) {
      throw new AssertionError(
          interaction.method()
              + " "
              + interaction.path()
              + " in state '"
              + interaction.state()
              + "' answered "
              + response.statusCode()
              + ", expected "
              + interaction.status()
              + ": "
              + raw);
    }
    Map<String, String> headers = new LinkedHashMap<>();
    if (interaction.raw()) {
      for (String name : RAW_HEADERS) {
        String value = response.getHeader(name);
        if (value == null) {
          throw new AssertionError(
              interaction.operationId() + " in state '" + interaction.state() + "' sent no " + name);
        }
        headers.put(name, value);
      }
    }
    JsonNode body;
    if (interaction.raw() || raw.isEmpty()) {
      body = JsonNodeFactory.instance.nullNode();
    } else {
      body = JSON.readTree(raw);
    }
    Freezer freezer =
        new Freezer().seed(params, committedParams).uniqueTokens(setup.uniqueTokens());
    ObjectNode frozenParams = JsonNodeFactory.instance.objectNode();
    params.forEach((k, v) -> frozenParams.put(k, freezer.freezeParam(v)));
    return new Recorded(freezer.freeze(body), frozenParams, freezer, headers);
  }

  private static void check(Path golden, String actual, boolean update, List<String> failures) {
    String failure = GoldenFiles.check(golden, actual, update, UnaryOperator.identity());
    if (failure != null) {
      failures.add(failure);
    }
  }

  private static String expand(String template, Map<String, String> params) {
    Matcher m = TEMPLATE_PARAM.matcher(template);
    StringBuilder out = new StringBuilder();
    while (m.find()) {
      String value = params.get(m.group(1));
      if (value == null) {
        throw new IllegalStateException(
            "Path " + template + " names {" + m.group(1) + "}, which the state does not return");
      }
      m.appendReplacement(out, Matcher.quoteReplacement(value));
    }
    m.appendTail(out);
    return out.toString();
  }

  /**
   * A JSON request body with every string value that is exactly {@code {param}} replaced by that
   * param's value; the index records the body unexpanded, so a consumer's pact sends the state's
   * own value (qits-3212's {@code migrationId}, {@code targetId}).
   */
  private static String expandBody(String body, Map<String, String> params) throws IOException {
    JsonNode tree = JSON.readTree(body);
    return JSON.writeValueAsString(expandNode(tree, params));
  }

  private static JsonNode expandNode(JsonNode node, Map<String, String> params) {
    if (node.isTextual()) {
      Matcher m = TEMPLATE_PARAM.matcher(node.asText());
      if (m.matches()) {
        String value = params.get(m.group(1));
        if (value == null) {
          throw new IllegalStateException(
              "Body names {" + m.group(1) + "}, which the state does not return");
        }
        return JsonNodeFactory.instance.textNode(value);
      }
      return node;
    }
    if (node.isObject()) {
      ObjectNode out = JsonNodeFactory.instance.objectNode();
      node.fields().forEachRemaining(f -> out.set(f.getKey(), expandNode(f.getValue(), params)));
      return out;
    }
    if (node.isArray()) {
      ArrayNode out = JsonNodeFactory.instance.arrayNode();
      node.forEach(e -> out.add(expandNode(e, params)));
      return out;
    }
    return node;
  }

  private static ArrayNode strings(List<String> values) {
    ArrayNode out = JsonNodeFactory.instance.arrayNode();
    values.forEach(out::add);
    return out;
  }

  /** slug → frozen params of every state in the committed index; empty when there is none yet. */
  static Map<String, Map<String, String>> committedParams(Path index) throws IOException {
    if (!Files.isRegularFile(index)) {
      return Map.of();
    }
    Map<String, Map<String, String>> out = new TreeMap<>();
    for (JsonNode state : JSON.readTree(index.toFile()).path("states")) {
      Map<String, String> params = new TreeMap<>();
      state
          .path("params")
          .fields()
          .forEachRemaining(p -> params.put(p.getKey(), p.getValue().asText()));
      out.put(state.path("slug").asText(), params);
    }
    return out;
  }

  private static List<String> committedJson(Path dir) throws IOException {
    if (!Files.isDirectory(dir)) {
      return List.of();
    }
    try (Stream<Path> files = Files.walk(dir)) {
      return files
          .filter(Files::isRegularFile)
          .filter(p -> p.getFileName().toString().endsWith(".json"))
          .map(p -> dir.relativize(p).toString().replace('\\', '/'))
          .sorted()
          .toList();
    }
  }
}
