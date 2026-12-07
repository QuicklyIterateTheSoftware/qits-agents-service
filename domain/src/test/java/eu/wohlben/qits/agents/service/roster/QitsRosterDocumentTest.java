package eu.wohlben.qits.agents.service.roster;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Pins the render of {@code agents/qits.yml} against the committed golden file. A failure means
 * the roster's canonical document changed: regenerate {@code qits-roster.json} from the real {@link
 * AgentRosterDocument#render} output, never hand-edit it to make this pass, and review its diff.
 * That diff is exactly the hash change that restarts the affected agent.
 */
class QitsRosterDocumentTest {

  @Test
  void rendersTheCommittedGoldenDocument() {
    AgentRoster qits =
        RosterFiles.load(QitsRosterDocumentTest.class.getClassLoader(), List.of("qits")).get(0);
    assertEquals(golden(), AgentRosterDocument.render(qits));
  }

  private static String golden() {
    String path = "qits-roster.json";
    try (InputStream in =
        QitsRosterDocumentTest.class.getClassLoader().getResourceAsStream(path)) {
      if (in == null) {
        fail("missing test resource " + path);
      }
      String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      return text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
    } catch (IOException e) {
      throw new UncheckedIOException("failed to read test resource " + path, e);
    }
  }
}
