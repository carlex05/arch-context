package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;

import java.io.*;
import java.util.*;

/** Pure projection plan. A layer is evidence for a translation, never an edit to the source. */
public final class AmeffCompatibility {
  private AmeffCompatibility() {}

  static final String TARGET = "AMEFF-3.1";
  static final Set<String> COMMON =
      Set.of("Function", "Process", "Event", "Service", "Collaboration", "Role");
  static final List<String> LAYERS = List.of("Business", "Application", "Technology");

  public record Mappings(String target, Map<String, String> mappings) {}

  public record Decision(
      String id,
      String source,
      String target,
      String reason,
      List<String> options,
      Set<String> evidence) {}

  public record Report(
      String target,
      boolean ready,
      boolean schemaValidated,
      int elements,
      int relationships,
      int views,
      List<Decision> decisions,
      List<String> errors,
      List<String> warnings) {
    Report validated() {
      return new Report(
          target, ready, true, elements, relationships, views, decisions, errors, warnings);
    }
  }

  static List<String> options(String type) {
    if (type.equals("Role")) return List.of("BusinessRole");
    if (!COMMON.contains(type)) return List.of(type);
    return LAYERS.stream().map(l -> l + type).toList();
  }

  static String nativeType(String type) throws IOException {
    if (!COMMON.contains(type) && Metamodel.TYPES.containsKey(type)) return type;
    for (String t : COMMON) if (options(t).contains(type)) return t;
    throw new IOException("Unsupported AMEFF type: " + type);
  }

  static String layer(String type) {
    if (type == null) return null;
    for (String l : LAYERS) if (type.startsWith(l)) return l;
    var t = Metamodel.TYPES.get(type);
    if (t == null) return null;
    return switch (t.domain()) {
      case APPLICATION -> "Application";
      case BUSINESS -> "Business";
      case TECHNOLOGY -> "Technology";
      default -> null;
    };
  }

  private record Hint(String id, String layer) {}

  static Report plan(Architecture g, Mappings config) throws IOException {
    if (config == null || !TARGET.equals(config.target()) || config.mappings() == null)
      throw new IOException("Expected target: AMEFF-3.1 and mappings by element ID");
    var overrides = config.mappings();
    var errors = new ArrayList<String>();
    var warnings = new ArrayList<String>();
    var types = new HashMap<String, String>();
    var decisions = new ArrayList<Decision>();
    var ids = new HashSet<String>();
    ids.add("archcontext-model");
    var queue = new ArrayDeque<Hint>();
    var hints = new HashMap<String, Set<String>>();
    var adjacent = new HashMap<String, List<String>>();
    for (var e : g.elements()) types.put(e.id(), e.type());
    for (String id : overrides.keySet()) {
      String type = types.get(id);
      if (type == null
          || !COMMON.contains(type)
          || overrides.get(id) == null
          || !options(type).contains(overrides.get(id)))
        errors.add("Invalid mapping: " + id + " -> " + overrides.get(id));
      else queue.add(new Hint(id, layer(overrides.get(id))));
    }
    for (var r : g.relationships()) {
      checkId(r.id(), ids, errors);
      String a = types.get(r.source()), b = types.get(r.target());
      if (a == null || b == null) {
        warnings.add("Relationship endpoint is another relationship: " + r.id());
        continue;
      }
      boolean x = COMMON.contains(a), y = COMMON.contains(b);
      if (x
          && y
          && Set.of("Assignment", "Composition", "Aggregation", "Realization", "Specialization")
              .contains(r.type())) {
        adjacent.computeIfAbsent(r.source(), k -> new ArrayList<>()).add(r.target());
        adjacent.computeIfAbsent(r.target(), k -> new ArrayList<>()).add(r.source());
      } else if (y && r.type().equals("Assignment") && layer(a) != null)
        queue.add(new Hint(r.target(), layer(a)));
      else if (x && r.type().equals("Access") && layer(b) != null)
        queue.add(new Hint(r.source(), layer(b)));
    }
    // Propagate all competing evidence before deciding, independent of edge order.
    while (!queue.isEmpty()) {
      var h = queue.remove();
      if (overrides.containsKey(h.id()) && !h.layer().equals(layer(overrides.get(h.id()))))
        continue;
      if (hints.computeIfAbsent(h.id(), k -> new TreeSet<>()).add(h.layer()))
        for (var next : adjacent.getOrDefault(h.id(), List.of()))
          queue.add(new Hint(next, h.layer()));
    }
    for (var e : g.elements()) {
      checkId(e.id(), ids, errors);
      if (!COMMON.contains(e.type())) continue;
      var evidence = hints.getOrDefault(e.id(), Set.of());
      var choices = options(e.type());
      var target = overrides.get(e.id());
      String reason = "explicit";
      if (target == null) {
        reason =
            evidence.isEmpty()
                ? "missing evidence"
                : evidence.size() > 1 ? "conflicting layers" : "graph";
        if (evidence.size() == 1) {
          String candidate = evidence.iterator().next() + e.type();
          if (choices.contains(candidate)) target = candidate;
          else reason = "no equivalent role in this layer";
        }
      }
      if (target == null)
        errors.add(e.id() + " (" + e.type() + "): " + reason + "; choose " + choices);
      decisions.add(new Decision(e.id(), e.type(), target, reason, choices, evidence));
    }
    for (var p : g.viewpoints()) {
      checkId(p.id(), ids, errors);
      try {
        ExchangeViews.checkPoint(p);
      } catch (IOException ex) {
        warnings.add(ex.getMessage() + " (preserved in model property)");
      }
    }
    var edges = new HashMap<String, Relationship>();
    for (var r : g.relationships()) edges.put(r.id(), r);
    for (var v : g.views()) {
      checkId(v.id(), ids, errors);
      for (String id : v.relationships()) {
        var edge = edges.get(id);
        if (!types.containsKey(edge.source()) || !types.containsKey(edge.target()))
          errors.add("Diagram requires element endpoints: " + id + " in " + v.id());
      }
    }
    if (!g.viewpoints().isEmpty())
      warnings.add("External tools may ignore custom viewpoint definitions.");
    if (g.views().isEmpty())
      warnings.add("No diagrams defined. Only model content will be exported.");
    if (!AmeffMetadata.from(g).empty())
      warnings.add(
          "Native extensions are stored in the ArchContext model property. Keep this property when"
              + " editing.");
    if (!decisions.isEmpty())
      warnings.add(
          "Layer projections are specific to AMEFF 3.1. Keep explicit mappings for subsequent"
              + " exports.");
    return new Report(
        TARGET,
        errors.isEmpty(),
        false,
        g.elements().size(),
        g.relationships().size(),
        g.views().size(),
        decisions,
        errors,
        warnings);
  }

  private static void checkId(String id, Set<String> ids, List<String> errors) {
    try {
      ArchitectureExchange.identifier(id, ids);
    } catch (IOException ex) {
      errors.add(ex.getMessage());
    }
  }

  static Viewpoint project(Viewpoint p) {
    var selectors = p.elementTypes().stream().flatMap(t -> options(t).stream()).distinct().toList();
    try {
      ExchangeViews.checkPoint(p);
      return new Viewpoint(
          p.id(),
          p.name(),
          p.stakeholders(),
          p.concerns(),
          selectors,
          p.relationshipTypes(),
          p.stakeholdersByConcern(),
          p.purposes(),
          p.content());
    } catch (IOException ex) {
      return new Viewpoint(
          p.id(), p.name(), List.of(), p.concerns(), selectors, p.relationshipTypes());
    }
  }

  static Architecture project(Architecture g, Report report) throws IOException {
    if (!report.ready()) throw new IOException(String.join("\n", report.errors()));
    var targets = new HashMap<String, String>();
    for (var d : report.decisions()) targets.put(d.id(), d.target());
    return new Architecture(
        g.elements().stream()
            .map(
                e ->
                    new Element(
                        e.id(),
                        targets.getOrDefault(e.id(), e.type()),
                        e.name(),
                        e.documentation()))
            .toList(),
        g.relationships(),
        g.viewpoints().stream().map(AmeffCompatibility::project).toList(),
        g.views());
  }
}
