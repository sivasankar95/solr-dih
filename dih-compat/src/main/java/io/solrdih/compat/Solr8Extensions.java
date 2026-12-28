package io.solrdih.compat;

import io.solrdih.DihException;
import io.solrdih.DihException.Kind;
import io.solrdih.config.DihConfig;
import io.solrdih.engine.Extensions;
import io.solrdih.engine.RowTransformer;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import javax.script.Invocable;
import javax.script.ScriptEngine;
import javax.script.ScriptEngineManager;
import javax.script.ScriptException;
import org.openjdk.nashorn.api.scripting.NashornScriptEngineFactory;
import org.apache.solr.handler.dataimport.ContextImpl;
import org.apache.solr.handler.dataimport.DataImportHandlerException;
import org.apache.solr.handler.dataimport.EventListener;
import org.apache.solr.handler.dataimport.Transformer;

/**
 * Loads classes and scripts written for Solr 8's DIH. They run with the full rights of the JVM, so
 * only installed JARs and trusted XML may name them.
 */
public final class Solr8Extensions implements Extensions {
  private static final String PACKAGE = "org.apache.solr.handler.dataimport.";

  private final ClassLoader loader;
  private final Object core;

  /** @param core the {@code SolrCore} that custom code can ask for, or null outside a server */
  public Solr8Extensions(ClassLoader loader, Object core) {
    this.loader = loader;
    this.core = core;
  }

  @Override
  public RowTransformer transformer(String name, DihConfig config) {
    if (name.startsWith("script:")) {
      return script(name.substring("script:".length()), config.script());
    }
    if (name.equals("HTMLStripTransformer") || name.equals(PACKAGE + "HTMLStripTransformer")) {
      return new HtmlStripTransformer();
    }
    Object o = create(name);
    if (o instanceof Transformer t) {
      return (row, context) ->
          translate(() -> t.transformRow(row, new ContextImpl(context, core, null)));
    }
    Method m;
    try {
      m = o.getClass().getMethod("transformRow", Map.class);
    } catch (NoSuchMethodException e) {
      throw new DihException(
          "Transformer " + name + " neither extends Transformer nor has transformRow(Map)");
    }
    return (row, context) -> {
      try {
        return m.invoke(o, row);
      } catch (InvocationTargetException e) {
        // Solr 8 dropped the row and carried on when this kind of transformer failed.
        throw new DihException(
            Kind.WARN, "Transformer " + name + " failed: " + e.getCause(), e.getCause());
      } catch (IllegalAccessException e) {
        throw new DihException("Transformer " + name + " is not public", e);
      }
    };
  }

  private RowTransformer script(String function, DihConfig.Script script) {
    if (script == null) {
      throw new DihException("script:" + function + " needs a <script> element");
    }
    ScriptEngine engine = new ScriptEngineManager(loader).getEngineByName(script.language());
    if (engine != null && engine.getFactory() instanceof NashornScriptEngineFactory nashorn) {
      // The Nashorn in Solr 8's Java gave scripts whole numbers as 3. By default, this one gives 3.0,
      // which would show in text fields.
      engine = nashorn.getScriptEngine(new String[] {"-doe", "--optimistic-types=true"}, loader);
    }
    if (!(engine instanceof Invocable invocable)) {
      throw new DihException("No usable script engine for language " + script.language());
    }
    try {
      engine.eval(script.text());
    } catch (ScriptException e) {
      throw new DihException("The <script> does not run: " + e.getMessage(), e);
    }
    if (engine.get(function) == null) {
      throw new DihException("The <script> has no function " + function);
    }
    return (row, context) ->
        translate(
            () -> {
              try {
                return invocable.invokeFunction(
                    function, row, new ContextImpl(context, core, null));
              } catch (ScriptException | NoSuchMethodException e) {
                throw new DihException("Function " + function + " failed: " + e.getMessage(), e);
              }
            });
  }

  @Override
  public Extensions.Evaluator evaluator(String className) {
    // Qualified, because Extensions has an Evaluator of its own.
    if (!(create(className)
        instanceof org.apache.solr.handler.dataimport.Evaluator e)) {
      throw new DihException("Function class " + className + " does not extend Evaluator");
    }
    return (arguments, variables) ->
        String.valueOf(
            translate(() -> e.evaluate(arguments, new FunctionContext(variables))));
  }

  @Override
  public Listener listener(String className) {
    if (!(create(className) instanceof EventListener l)) {
      throw new DihException(className + " does not implement EventListener");
    }
    return (context, failure) ->
        translate(
            () -> {
              l.onEvent(new ContextImpl(context, core, failure));
              return null;
            });
  }

  private Object create(String name) {
    try {
      Class<?> c;
      try {
        c = Class.forName(name, true, loader);
      } catch (ClassNotFoundException e) {
        c = Class.forName(PACKAGE + name, true, loader);
      }
      return c.getConstructor().newInstance();
    } catch (ClassNotFoundException e) {
      throw new DihException("Class " + name + " is not installed", e);
    } catch (ReflectiveOperationException | LinkageError e) {
      throw new DihException("Class " + name + " cannot be used: " + e, e);
    }
  }

  private interface Call {
    Object run();
  }

  private static Object translate(Call call) {
    try {
      return call.run();
    } catch (DataImportHandlerException e) {
      Kind kind =
          switch (e.getErrCode()) {
            case DataImportHandlerException.SEVERE -> Kind.ABORT;
            case DataImportHandlerException.SKIP -> Kind.SKIP_DOCUMENT;
            case DataImportHandlerException.SKIP_ROW -> Kind.SKIP_ROW;
            default -> Kind.WARN;
          };
      throw new DihException(kind, String.valueOf(e.getMessage()), e);
    }
  }
}
