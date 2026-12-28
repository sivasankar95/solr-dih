package io.solrdih.transform;

import io.solrdih.engine.RowContext;
import io.solrdih.engine.RowTransformer;
import java.util.Locale;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.event.Level;

/** Logs {@code logTemplate} at {@code logLevel} for each row. */
final class LogTransformer implements RowTransformer {
  private static final Logger log = LoggerFactory.getLogger(LogTransformer.class);

  @Override
  public Object transform(Map<String, Object> row, RowContext context) {
    String template = context.entity().attribute("logTemplate");
    String name = context.variables().replace(context.entity().attribute("logLevel"));
    if (template != null && name != null) {
      for (Level level : Level.values()) {
        if (level.name().toLowerCase(Locale.ROOT).equals(name) && log.isEnabledForLevel(level)) {
          log.atLevel(level).log(context.variables().replace(template));
        }
      }
    }
    return row;
  }
}
