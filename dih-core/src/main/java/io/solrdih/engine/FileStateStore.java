package io.solrdih.engine;

import io.solrdih.DihException;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Properties;
import java.util.TreeMap;

/** Stores the state in a properties file that is replaced as a whole. */
public final class FileStateStore implements StateStore {
  private final Path file;

  public FileStateStore(Path file) {
    this.file = file.toAbsolutePath();
  }

  @Override
  public Map<String, String> load() {
    Map<String, String> out = new TreeMap<>();
    if (Files.exists(file)) {
      try {
        Properties p = new Properties();
        p.load(new StringReader(Files.readString(file)));
        p.forEach((k, v) -> out.put(k.toString(), v.toString()));
      } catch (IOException | IllegalArgumentException e) {
        throw new DihException("Cannot read the import state in " + file, e);
      }
    }
    return out;
  }

  @Override
  public void save(Map<String, String> state) {
    StringBuilder text = new StringBuilder();
    new TreeMap<>(state)
        .forEach((k, v) -> text.append(escape(k)).append('=').append(escape(v)).append('\n'));
    Path next = file.resolveSibling(file.getFileName() + ".next");
    try {
      Files.createDirectories(file.getParent());
      try (FileChannel c =
          FileChannel.open(
              next,
              StandardOpenOption.CREATE,
              StandardOpenOption.WRITE,
              StandardOpenOption.TRUNCATE_EXISTING)) {
        ByteBuffer b = ByteBuffer.wrap(text.toString().getBytes(StandardCharsets.UTF_8));
        while (b.hasRemaining()) {
          c.write(b);
        }
        c.force(true);
      }
      Files.move(
          next, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      try (FileChannel dir = FileChannel.open(file.getParent())) {
        dir.force(true);
      } catch (IOException e) {
        // Some systems cannot sync a folder. The file itself is already complete.
      }
    } catch (IOException e) {
      throw new DihException("Cannot save the import state in " + file + ": " + e, e);
    }
  }

  private static String escape(String s) {
    return s.replaceAll("([\\\\=: #!])", "\\\\$1").replace("\n", "\\n").replace("\r", "\\r");
  }
}
