package com.example.legacy;

import org.apache.solr.handler.dataimport.Context;
import org.apache.solr.handler.dataimport.EventListener;

/** Deletes a marker document, which shows that the event was delivered. */
public class Listener implements EventListener {
  @Override
  public void onEvent(Context ctx) {
    ctx.deleteDoc("seed-b");
  }
}
