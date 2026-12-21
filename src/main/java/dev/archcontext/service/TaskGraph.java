package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;
import dev.archcontext.service.ArchitectureContextService.Context;
import java.util.*;

/** Request-local, deterministic selection. Never writes inferred facts into the model. */
final class TaskGraph {
  record Step(String from, Relationship edge, int depth) {}
  final Map<String,Element> nodes=new TreeMap<>();
  final Map<String,List<Relationship>> adjacency=new HashMap<>();
  final Map<String,Step> paths=new LinkedHashMap<>();
  final Set<String> roots=new LinkedHashSet<>();
  final Set<String> skippedLinks=new TreeSet<>();
  final Map<String,Relationship> selected=new TreeMap<>();
  final List<Viewpoint> points;
  final List<Object> excluded=new ArrayList<>();
  private final TaskContextService.Query q;
  private final Set<String> members=new HashSet<>();

  TaskGraph(Context model, Architecture a, TaskContextService.Query q) {
    this.q=q;
    model.elements().forEach(e->nodes.put(e.id(),e));
    for (Relationship r : model.relationships()) {
      adjacency.computeIfAbsent(r.source(),k->new ArrayList<>()).add(r);
      adjacency.computeIfAbsent(r.target(),k->new ArrayList<>()).add(r);
      if (r.source().equals(q.plateauId()) && Set.of("Aggregation","Composition").contains(r.type()))
        members.add(r.target());
    }
    adjacency.values().forEach(list->list.sort(Comparator.comparing(Relationship::id)));
    if (q.plateauId()!=null && (!nodes.containsKey(q.plateauId())
        || !nodes.get(q.plateauId()).type().equals("Plateau")))
      throw new IllegalArgumentException("Unknown plateau: "+q.plateauId());
    points=a.viewpoints().stream().filter(p->q.viewpoint()==null || q.viewpoint().equals(p.id()))
        .filter(p->p.concerns().containsAll(q.concerns()) && p.stakeholders().containsAll(q.stakeholders()))
        .filter(p->q.concerns().stream().allMatch(c->
            p.stakeholdersByConcern().getOrDefault(c,p.stakeholders()).containsAll(q.stakeholders())))
        .sorted(Comparator.comparing(Viewpoint::id)).toList();
    if (filtered() && points.isEmpty()) throw new IllegalArgumentException("No matching viewpoint and audience");
    for (String id : q.requirementIds()) {
      String key=id;
      if (q.specId()!=null) {
        var matches=model.provenance().stream().filter(p->q.specId().equals(p.specId())
            && (id.equals(p.sourceId()) || id.equals(p.elementId()))
            && nodes.get(p.elementId()).type().equals("Requirement")).map(p->p.elementId()).distinct().toList();
        if (matches.size()!=1) throw new IllegalArgumentException("Unknown or ambiguous requirement in spec: "+id);
        key=matches.getFirst();
      }
      Element e=nodes.get(key);
      if (e==null || !e.type().equals("Requirement") || !allowed(e,true))
        throw new IllegalArgumentException("Unknown or out-of-scope requirement: "+id);
      roots.add(key);
    }
    walk();
  }

  private boolean filtered() {
    return q.viewpoint()!=null || !q.concerns().isEmpty() || !q.stakeholders().isEmpty();
  }

  List<String> viewpoints() {
    return filtered()?points.stream().map(Viewpoint::id).toList():List.of();
  }

  private boolean allowed(Element e,boolean seed) {
    var t=Metamodel.TYPES.get(e.type());
    return (q.plateauId()==null || members.contains(e.id()))
        && (seed || q.domains().isEmpty() || q.domains().contains(t.domain().name()))
        && (seed || q.aspects().isEmpty() || q.aspects().contains(t.aspect().name()))
        && (!filtered() || points.stream().anyMatch(p->p.elementTypes().contains(e.type())));
  }

  private boolean follow(Relationship edge,String from,int depth) {
    boolean forward=edge.source().equals(from);
    String type=edge.type();
    if (!q.traversal().isEmpty()) {
      var rule=q.traversal().get(type);
      return rule!=null && depth<=rule.maxDepth()
          && (rule.direction().equals("both") || rule.direction().equals(forward?"outgoing":"incoming"));
    }
    if (type.equals("Association")) return false;
    boolean impact=q.perspective().equals("impact") || (q.perspective().equals("auto") && q.task().equals("impact"));
    // Upward traceability must not fan back out through a shared outcome or goal.
    if (!impact && type.equals("Realization") && !forward && !roots.contains(from)
        && Metamodel.TYPES.get(nodes.get(from).type()).domain()==Metamodel.Domain.MOTIVATION) return false;
    if (q.task().equals("testing") && Set.of("Triggering","Flow").contains(type)) return true;
    if (q.task().equals("design") && type.equals("Serving")) return true;
    return switch(type) {
      case "Serving" -> impact || !forward;
      case "Access","Flow","Triggering" -> impact || forward;
      case "Composition","Aggregation" -> forward && !nodes.get(from).type().equals("Plateau");
      case "Influence" -> impact || q.task().equals("analysis");
      case "Realization" -> impact || !forward || Set.of("Requirement","Outcome","Goal","Principle")
          .contains(nodes.get(from).type());
      default -> true;
    };
  }

  private boolean accepts(Element candidate) {
    var domain=Metamodel.TYPES.get(candidate.type()).domain();
    return switch(q.perspective()) {
      case "business" -> Set.of("MOTIVATION","BUSINESS","STRATEGY","COMMON").contains(domain.name());
      case "technical" -> Set.of("COMMON","APPLICATION","TECHNOLOGY","CROSS_DOMAIN").contains(domain.name());
      case "operational" -> Set.of("COMMON","APPLICATION","TECHNOLOGY","IMPLEMENTATION_MIGRATION").contains(domain.name());
      case "data" -> Set.of("DataObject","BusinessObject","Artifact","ApplicationComponent","ApplicationInterface","Service","Process","Function").contains(candidate.type());
      case "governance" -> domain==Metamodel.Domain.MOTIVATION;
      case "auto" -> filtered() || !q.traversal().isEmpty() || !q.task().equals("analysis") ||
          domain==Metamodel.Domain.MOTIVATION || domain==Metamodel.Domain.STRATEGY;
      default -> true;
    };
  }

  private void exclude(Relationship r,String from,String reason) {
    if (q.explainSelection()) excluded.add(Map.of("excludedEdge",r.id(),"from",from,"reason",reason));
  }

  private void walk() {
    var queue=new ArrayDeque<>(roots);
    for (String id : roots) paths.put(id,new Step(null,null,0));
    while (!queue.isEmpty()) {
      String id=queue.remove();
      int depth=paths.get(id).depth()+1;
      if (depth>q.maxDepth()) continue;
      for (Relationship r : adjacency.getOrDefault(id,List.of())) {
        if (!follow(r,id,depth)) { exclude(r,id,"direction-or-traversal"); continue; }
        String next=r.source().equals(id)?r.target():r.source();
        Element e=nodes.get(next);
        if (e==null) { skippedLinks.add(r.id()); continue; }
        if (!allowed(e,roots.contains(next))) { exclude(r,id,"selector"); continue; }
        if (filtered() && points.stream().noneMatch(p->p.elementTypes().contains(e.type())
            && p.elementTypes().contains(nodes.get(id).type()) && p.relationshipTypes().contains(r.type()))) {
          exclude(r,id,"viewpoint"); continue;
        }
        if (!roots.contains(next) && !accepts(e)) { exclude(r,id,"perspective"); continue; }
        selected.put(r.id(),r);
        if (paths.putIfAbsent(next,new Step(id,r,depth))==null) queue.add(next);
        if (paths.size()>5000 || selected.size()>15000)
          throw new IllegalArgumentException("Narrow the task scope or depth");
      }
    }
  }

  Set<String> reachable(String root) {
    Set<String> seen=new LinkedHashSet<>(List.of(root));
    var queue=new ArrayDeque<>(seen);
    Map<String,Integer> depth=new HashMap<>();
    depth.put(root,0);
    while (!queue.isEmpty()) {
      String id=queue.remove();
      int d=depth.get(id)+1;
      if (d>q.maxDepth()) continue;
      for (var edge : adjacency.getOrDefault(id,List.of())) {
        if (!selected.containsKey(edge.id()) || !follow(edge,id,d)) continue;
        String next=edge.source().equals(id)?edge.target():edge.source();
        if (seen.add(next)) { depth.put(next,d); queue.add(next); }
      }
    }
    return seen;
  }
}
