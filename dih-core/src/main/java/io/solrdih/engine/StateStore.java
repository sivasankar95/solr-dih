package io.solrdih.engine;

import java.util.Map;
import java.util.TreeMap;

/** Keeps one handler's import state between runs and restarts. */
public interface StateStore {
  Map<String, String> load();

  /** Replaces the whole state. After a crash, either the old or the new state must be readable. */
  void save(Map<String, String> state);

  /** Forgets everything when the program ends, so deltas work only within it. */
  static StateStore inMemory() {
    return new StateStore() {
      private Map<String, String> state = Map.of();

      @Override
      public synchronized Map<String, String> load() {
        return new TreeMap<>(state);
      }

      @Override
      public synchronized void save(Map<String, String> state) {
        this.state = Map.copyOf(state);
      }
    };
  }
}
