package org.apache.solr.handler.dataimport;

import java.util.ArrayList;
import java.util.List;

/** Same signature as in Solr 8.11, for custom {@code <function>} classes. */
public abstract class Evaluator {
  public abstract String evaluate(String expression, Context context);

  /** Splits the arguments into strings, doubles and variables. */
  protected List<Object> parseParams(String expression, VariableResolver vr) {
    List<Object> out = new ArrayList<>();
    String[] parts = expression.trim().split(",");
    for (int i = 0; i < parts.length; i++) {
      String part = parts[i].trim();
      if (part.startsWith("'")) {
        // A quoted text may itself contain commas.
        StringBuilder text = new StringBuilder(part);
        while (text.length() < 2 || text.charAt(text.length() - 1) != '\'') {
          if (++i == parts.length) {
            throw new DataImportHandlerException(
                DataImportHandlerException.SEVERE, "invalid string in " + expression);
          }
          text.append(',').append(parts[i].stripTrailing());
        }
        out.add(text.substring(1, text.length() - 1).replace("\\'", "'"));
      } else if (!part.isEmpty() && Character.isDigit(part.charAt(0))) {
        out.add(Double.valueOf(part));
      } else {
        out.add(getVariableWrapper(part, vr));
      }
    }
    return out;
  }

  protected VariableWrapper getVariableWrapper(String s, VariableResolver vr) {
    return new VariableWrapper(s, vr);
  }

  protected static class VariableWrapper {
    public final String varName;
    public final VariableResolver vr;

    public VariableWrapper(String s, VariableResolver vr) {
      this.varName = s;
      this.vr = vr;
    }

    public Object resolve() {
      return vr.resolve(varName);
    }

    @Override
    public String toString() {
      return String.valueOf(vr.resolve(varName));
    }
  }
}
