package dev.archcontext.service;

import static dev.archcontext.service.TaskContextService.*;
import static dev.archcontext.service.WorkspaceFormatService.*;

import java.util.*;

/**
 * Strict pages repeat required context. Optional records have stable offsets in traversal order.
 */
final class ContextPages {
  private record Item(Runnable append, Runnable remove) {}

  private final List<Item> items = new ArrayList<>();

  static Map<String, Object> paths(Map<String, Object> out, Query q, Map<String, Object> paths) {
    var pages = new ContextPages();
    var page = new LinkedHashMap<String, Object>();
    out.put("explicitPaths", page);
    paths.forEach(
        (key, value) ->
            pages.items.add(new Item(() -> page.put(key, value), () -> page.remove(key))));
    return pages.render(out, q);
  }

  static Map<String, Object> briefing(Map<String, Object> out, Query q, Set<String> required) {
    var pages = new ContextPages();
    for (String name :
        List.of(
            "elements",
            "relationships",
            "governance",
            "details",
            "measurements",
            "provenance",
            "derived")) {
      if (name.equals("governance") && !"paged".equals(q.governanceMode())) continue;
      if (!(out.get(name) instanceof List<?> records)) continue;
      var page = new ArrayList<Object>();
      out.put(name, page);
      for (Object value : records) {
        if ((value instanceof Element e && required.contains(e.id()))
            || (name.equals("elements")
                && value instanceof Map<?, ?> m
                && required.contains(m.get("id")))
            || (value instanceof Relationship r
                && required.contains(r.source())
                && required.contains(r.target()))) {
          page.add(value);
        } else pages.items.add(new Item(() -> page.add(value), page::removeLast));
      }
    }
    if (out.get("sourceFiles") instanceof Map<?, ?> files) {
      var page = new LinkedHashMap<Object, Object>();
      out.put("sourceFiles", page);
      files.forEach(
          (k, v) -> pages.items.add(new Item(() -> page.put(k, v), () -> page.remove(k))));
    }
    return pages.render(out, q);
  }

  private Map<String, Object> render(Map<String, Object> out, Query q) {
    int start = q.offset(), end = items.size();
    if (start > 0 && start >= end) throw new IllegalArgumentException("Offset outside context");
    out.keySet()
        .removeAll(
            List.of(
                "available",
                "omittedCount",
                "omittedRelationshipCount",
                "omittedDetailCount",
                "omittedDerivedCount"));
    out.put("offset", start);
    out.put("totalOptionalItems", end);
    if (start < end) out.put("nextOffset", start);

    int limit = Math.min(end - start, Objects.requireNonNullElse(q.pageSize(), 500));
    for (int i = start; i < start + limit; i++) {
      var item = items.get(i);
      item.append.run();
      if (i + 1 < end) out.put("nextOffset", i + 1);
      else out.remove("nextOffset");
      if (measure(out, q) > q.tokenBudget()) {
        if (i == start) {
          // A single optional record can be larger than the remainder. Deliver the
          // mandatory context and tell clients exactly how to resume this page.
          int minimum = minimum(out);
          item.remove.run();
          out.put("nextOffset", i);
          out.put("nextItemMinimumBudget", minimum);
          if (minimum(out) > minimum) {
            // A tiny record can cost less than the continuation hint itself.
            out.remove("nextItemMinimumBudget");
            item.append.run();
            if (i + 1 < end) out.put("nextOffset", i + 1);
            else out.remove("nextOffset");
          }
          return finish(out, q);
        }
        item.remove.run();
        out.put("nextOffset", i);
        break;
      }
    }
    return finish(out, q);
  }
}
