package com.example.legacy;

import java.util.Map;

/** The simplest Solr 8 style: any class with transformRow(Map). */
public class MapStyle {
  public Object transformRow(Map<String, Object> row) {
    if ("bad".equals(row.get("title"))) {
      throw new IllegalStateException("bad title");
    }
    row.put("upper_s", String.valueOf(row.get("title")).toUpperCase());
    return row;
  }
}
