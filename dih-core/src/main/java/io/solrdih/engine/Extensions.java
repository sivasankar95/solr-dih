package io.solrdih.engine;

import io.solrdih.DihException;
import io.solrdih.config.DihConfig;

/**
 * Finds code that the engine does not contain, such as custom transformers and scripts. Every
 * method is called before the clean step, and throws if the code is missing or unusable.
 */
public interface Extensions {
  /** @param name an entry of a {@code transformer} attribute, such as {@code script:fix} */
  RowTransformer transformer(String name, DihConfig config);

  Evaluator evaluator(String className);

  Listener listener(String className);

  /** A function that can be called as {@code ${dih.functions.name(...)}}. */
  interface Evaluator {
    String evaluate(String arguments, Variables variables);
  }

  interface Listener {
    /** @param failure the problem that ended the import, or null */
    void onEvent(RowContext context, Exception failure);
  }

  /** Allows only what is built into the engine. */
  Extensions NONE =
      new Extensions() {
        @Override
        public RowTransformer transformer(String name, DihConfig config) {
          throw new DihException("Transformer " + name + " is not available");
        }

        @Override
        public Evaluator evaluator(String className) {
          throw new DihException("Function class " + className + " is not available");
        }

        @Override
        public Listener listener(String className) {
          throw new DihException("Event listener " + className + " is not available");
        }
      };
}
