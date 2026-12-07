package eu.wohlben.qits.agents.service.reconcile;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Properties;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * Every roster file in the domain module is named in {@code qits.agents.roster-projects}. The
 * service reads only the files named there (a native image cannot list a classpath directory), so
 * a file added without its name would be ignored without a word. Reads the sources on disk; the
 * reverse case, a name without its file, fails the boot (RosterFiles.load).
 */
class RosterFilesListedTest {

  private static final Path ROSTERS = Path.of("..", "domain", "src", "main", "resources", "agents");

  private static final Path PROPERTIES = Path.of("src", "main", "resources", "application.properties");

  @Test
  void everyRosterFileIsNamedInTheProperty() throws IOException {
    List<String> onDisk;
    try (Stream<Path> files = Files.list(ROSTERS)) {
      onDisk =
          files
              .map(file -> file.getFileName().toString())
              .filter(name -> name.endsWith(".yml"))
              .map(name -> name.substring(0, name.length() - ".yml".length()))
              .sorted()
              .toList();
    }
    assertTrue(onDisk.contains("qits"), "the scan must see agents/qits.yml: " + onDisk);

    Properties properties = new Properties();
    try (Reader in = Files.newBufferedReader(PROPERTIES)) {
      properties.load(in);
    }
    String named = properties.getProperty("qits.agents.roster-projects", "");
    List<String> listed =
        Arrays.stream(named.split(",")).map(String::trim).filter(s -> !s.isEmpty()).sorted().toList();

    assertEquals(
        onDisk,
        listed,
        "qits.agents.roster-projects in application.properties must name every file in "
            + ROSTERS
            + "; a file not named there is never read");
  }
}
