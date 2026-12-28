package io.solrdih;

import static org.junit.jupiter.api.Assertions.*;

import io.solrdih.engine.FileStateStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileStateStoreTest {
  @Test
  void keepsValuesAndSurvivesALeftoverPartialWrite(@TempDir Path dir) throws Exception {
    Path file = dir.resolve("new/state.properties");
    var state = Map.of("p.cutoff", "2026-01-01 10:00:00", "a b=c:#", "ü \\ \n x");
    new FileStateStore(file).save(state);
    Files.writeString(dir.resolve("new/state.properties.next"), "half a li");
    assertEquals(state, new FileStateStore(file).load());
  }
}
