package io.solrdih.compat;

import io.solrdih.engine.Variables;
import org.apache.solr.handler.dataimport.ContextImpl;
import org.apache.solr.handler.dataimport.VariableResolver;

/** What a custom function sees. Solr 8 also gave functions nothing but the variables. */
final class FunctionContext extends ContextImpl {
  private final Variables variables;

  FunctionContext(Variables variables) {
    super(null, null, null);
    this.variables = variables;
  }

  @Override
  public VariableResolver getVariableResolver() {
    return new VariableResolver(variables);
  }

  @Override
  public String replaceTokens(String template) {
    return variables.replace(template);
  }

  @Override
  public String getEntityAttribute(String name) {
    return null;
  }
}
