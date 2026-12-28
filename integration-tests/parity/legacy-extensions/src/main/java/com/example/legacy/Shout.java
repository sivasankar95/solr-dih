package com.example.legacy;

import org.apache.solr.handler.dataimport.Context;
import org.apache.solr.handler.dataimport.Evaluator;

/** A custom function. */
public class Shout extends Evaluator {
  @Override
  public String evaluate(String expression, Context context) {
    StringBuilder out = new StringBuilder();
    for (Object o : parseParams(expression, context.getVariableResolver())) {
      out.append(o).append('!');
    }
    return out.toString();
  }
}
