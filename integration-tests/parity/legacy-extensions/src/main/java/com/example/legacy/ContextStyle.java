package com.example.legacy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.apache.solr.handler.dataimport.Context;
import org.apache.solr.handler.dataimport.DataImportHandlerException;
import org.apache.solr.handler.dataimport.Transformer;

/** Uses most of the DIH context. */
public class ContextStyle extends Transformer {
  @Override
  public Object transformRow(Map<String, Object> row, Context ctx) {
    String title = String.valueOf(row.get("title"));
    if (title.equals("bad")) {
      throw new DataImportHandlerException(DataImportHandlerException.SKIP, "skip it");
    }
    Integer n = (Integer) ctx.getSessionAttribute("n", Context.SCOPE_GLOBAL);
    n = n == null ? 1 : n + 1;
    ctx.setSessionAttribute("n", n, Context.SCOPE_GLOBAL);
    row.put("seq_i", n);
    row.put("attr_s", ctx.getEntityAttribute("custom") + "/" + ctx.getResolvedEntityAttribute("custom"));
    row.put("root_s", ctx.isRootEntity() + "/" + (ctx.getParentContext() == null) + "/" + ctx.currentProcess());
    row.put("param_s", String.valueOf(ctx.getRequestParameters().get("greeting")));
    row.put("var_s", ctx.getVariableResolver().replaceTokens("${p.title}|${p.nope}|" + ctx.resolve("p.id")));
    row.put("core_s", ctx.getSolrCore().getName());
    row.put("script_s", String.valueOf(ctx.getScriptLanguage()));
    StringBuilder fields = new StringBuilder();
    for (Map<String, String> f : ctx.getAllEntityFields()) {
      fields.append(f.get("column")).append('>').append(f.get("name")).append(f.get("mine")).append(' ');
    }
    row.put("fields_s", fields.toString());
    Iterator<?> owners = (Iterator<?>) ctx.getDataSource("h2").getData("SELECT COUNT(*) AS c FROM owner");
    owners.hasNext(); // Solr 8 moves to the row here, not in next()
    row.put("count_s", ((Map<?, ?>) owners.next()).get("c").toString());
    if (title.equals("split")) {
      Map<String, Object> second = new HashMap<>(row);
      second.put("id", row.get("id") + "-b");
      List<Map<String, Object>> both = new ArrayList<>();
      both.add(row);
      both.add(second);
      return both;
    }
    return title.equals("drop") ? null : row;
  }
}
