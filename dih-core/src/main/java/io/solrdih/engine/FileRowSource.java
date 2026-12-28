package io.solrdih.engine;

import io.solrdih.DihException;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/** Solr 8's {@code FileDataSource}: each line of a file is one row, in the column rawLine. */
final class FileRowSource implements RowSource {
  private final Path base;
  private final Charset charset;

  FileRowSource(Map<String, String> settings) {
    base = Path.of(settings.getOrDefault("basePath", "")).toAbsolutePath();
    try {
      charset = Charset.forName(settings.getOrDefault("encoding", "UTF-8"));
    } catch (IllegalArgumentException e) {
      throw new DihException("Unknown file encoding " + settings.get("encoding"), e);
    }
  }

  @Override
  public void check() {}

  void requireFile(String name) {
    Path file = base.resolve(name);
    if (!Files.isRegularFile(file) || !Files.isReadable(file)) {
      throw new DihException("Cannot read the file " + file);
    }
  }

  /** @param name an absolute path, or one below {@code basePath} */
  @Override
  public Rows query(String name) {
    requireFile(name);
    BufferedReader reader;
    try {
      // This reader replaces bytes that are not valid text, as Solr 8 did, instead of failing.
      reader =
          new BufferedReader(new InputStreamReader(Files.newInputStream(base.resolve(name)), charset));
    } catch (IOException e) {
      throw new DihException("Cannot read the file " + name + ": " + e.getMessage(), e);
    }
    return new Rows() {
      @Override
      public Map<String, Object> next() {
        try {
          String line = reader.readLine();
          if (line == null) {
            return null;
          }
          Map<String, Object> row = new HashMap<>();
          row.put("rawLine", line);
          return row;
        } catch (IOException e) {
          throw new DihException("Cannot read the file " + name + ": " + e.getMessage(), e);
        }
      }

      @Override
      public void close() {
        try {
          reader.close();
        } catch (IOException e) {
          // Everything that was needed has been read.
        }
      }
    };
  }

  @Override
  public void cancel() {}

  @Override
  public void close() {}
}
