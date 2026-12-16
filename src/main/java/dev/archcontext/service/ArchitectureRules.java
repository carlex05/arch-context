package dev.archcontext.service;

import dev.archcontext.service.WorkspaceFormatService.*;
import java.io.*;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Matrix and two-premise rules adapted from Linked.Archi (CC BY 4.0), see format docs. */
public final class ArchitectureRules {
  private ArchitectureRules() {}
  private static final String LINK = "QualifiedRelationship";
  private static final List<String> STRUCT = List.of("Realization","Assignment","Aggregation","Composition");
  private static final List<String> DEP = List.of("Association","Influence","Access","Serving");
  private static final Set<String> DYNAMIC = Set.of("Triggering","Flow");
  private static final Set<String> KINDS = Metamodel.LINKS;
  private static final Map<String,Boolean> TABLE = load();

  private static Map<String,Boolean> load() {
    Map<String,Boolean> table = new HashMap<>();
    try (var reader = new BufferedReader(new InputStreamReader(Objects.requireNonNull(
        ArchitectureRules.class.getResourceAsStream("/archimate/permissions.txt")), StandardCharsets.UTF_8))) {
      for (String line; (line = reader.readLine()) != null;) {
        if (line.startsWith("#")) continue;
        String[] parts = line.split(" ");
        if (parts.length!=4 || !KINDS.contains(parts[1]) || !Set.of("D","I").contains(parts[3])
            || !(Metamodel.TYPES.containsKey(parts[0]) || LINK.equals(parts[0]))
            || !(Metamodel.TYPES.containsKey(parts[2]) || Set.of("ModelConcept","Element",LINK).contains(parts[2])))
          throw new IllegalStateException("Invalid relationship table row: "+line);
        table.put(parts[0]+" "+parts[1]+" "+parts[2], parts[3].equals("D"));
      }
    } catch (IOException e) { throw new UncheckedIOException(e); }
    return Map.copyOf(table);
  }

  static boolean allowed(String source, String kind, String target, boolean direct) {
    String key = source+" "+kind+" ";
    for (String type : List.of(target, "ModelConcept", LINK.equals(target) ? LINK : "Element")) {
      Boolean permission = TABLE.get(key + type);
      if (permission != null && (!direct || permission)) return true;
    }
    return false;
  }

  private static void check(boolean ok, String message) throws IOException {
    if (!ok) throw new IOException(message);
  }

  private static boolean junction(String type) {
    return "AndJunction".equals(type) || "OrJunction".equals(type);
  }

  static void multiplicity(String value, String endpoint) throws IOException {
    if (value == null) return;
    check(!junction(endpoint), "Multiplicity on a junction");
    if (value.matches("[1-9][0-9]*|[*]")) return;
    check(value.matches("(0|[1-9][0-9]*)[.][.]([1-9][0-9]*|[*])"), "Invalid multiplicity: "+value);
    String[] limits = value.split("[.][.]");
    check(limits[1].equals("*") || new BigInteger(limits[1]).compareTo(new BigInteger(limits[0])) > 0,
        "Invalid multiplicity bounds: "+value);
  }

  static void validate(List<Element> elements, List<Relationship> edges, Architecture model)
      throws IOException {
    ArchitectureExtensions.validate(model,elements);
    Map<String,String> types = new HashMap<>();
    for (Element e : elements) types.put(e.id(), e.type());
    Map<String,Relationship> links = new HashMap<>();
    for (Relationship r : edges) {
      check(r != null && r.id()!=null && !r.id().isBlank() && KINDS.contains(r.type()),
          "Invalid relationship: "+r);
      check(types.putIfAbsent(r.id(),LINK)==null,"Duplicate architecture id: "+r.id());
      links.put(r.id(),r);
    }
    Map<String,List<Relationship>> incoming = new HashMap<>(), outgoing = new HashMap<>();
    for (Relationship r : edges) {
      String a = types.get(r.source()), b = types.get(r.target());
      check(a!=null && b!=null,"Dangling relationship: "+r.id());
      multiplicity(r.sourceMultiplicity(),a);
      multiplicity(r.targetMultiplicity(),b);
      if (junction(b) && "Aggregation".equals(r.type())
          && Set.of("Grouping","Plateau","Location").contains(a)) continue;
      incoming.computeIfAbsent(r.target(),k->new ArrayList<>()).add(r);
      outgoing.computeIfAbsent(r.source(),k->new ArrayList<>()).add(r);
      if (!junction(a) && !junction(b)) direct(a,r.type(),b);
    }
    for (Element e : elements) {
      if (!junction(e.type())) continue;
      String id = e.id();
      check(incoming.containsKey(id) && outgoing.containsKey(id),"Incomplete junction: "+id);
      String kind = incoming.get(id).getFirst().type();
      for (var map : List.of(incoming,outgoing))
        for (var r : map.get(id)) check(r.type().equals(kind),"Mixed junction: "+id);
      Set<String> sources = ends(id,incoming,types,true);
      Set<String> targets = ends(id,outgoing,types,false);
      check(!sources.isEmpty() && !targets.isEmpty(),"Disconnected junction: "+id);
      for (String a : sources) for (String b : targets) direct(a,kind,b);
    }

    Map<String,Viewpoint> viewpoints = new HashMap<>();
    for (Viewpoint p : model.viewpoints()) {
      check(p!=null && valid(p.id()) && valid(p.name()) && viewpoints.put(p.id(),p)==null,
          "Invalid or duplicate viewpoint");
      check(strings(p.stakeholders()) && strings(p.concerns()) && strings(p.elementTypes())
          && strings(p.relationshipTypes()) && ArchitectureContextService.TYPES.containsAll(p.elementTypes())
          && KINDS.containsAll(p.relationshipTypes()),"Invalid viewpoint: "+p.id());
      check(strings(p.purposes()) && strings(p.content()),"Invalid viewpoint classification: "+p.id());
      for (var entry : p.stakeholdersByConcern().entrySet())
        check(p.concerns().contains(entry.getKey()) && strings(entry.getValue())
            && p.stakeholders().containsAll(entry.getValue()),"Invalid concern audience: "+p.id());
    }
    Set<String> views = new HashSet<>();
    for (View v : model.views()) {
      check(v!=null && valid(v.id()) && views.add(v.id()) && viewpoints.containsKey(v.viewpoint())
          && strings(v.elements()) && strings(v.relationships()),"Invalid view: "+v);
      check(valid(v.name()) && v.elements().containsAll(v.layout().keySet()),"Invalid view layout: "+v.id());
      for (Bounds box : v.layout().values())
        check(box!=null && box.x()>=0 && box.y()>=0 && box.width()>0 && box.height()>0,
            "Invalid node bounds: "+v.id());
      Viewpoint p = viewpoints.get(v.viewpoint());
      Set<String> members = new HashSet<>(v.elements());
      members.addAll(v.relationships());
      for (String id : v.elements())
        check(types.containsKey(id) && p.elementTypes().contains(types.get(id)), "Element outside viewpoint: "+id);
      for (String id : v.relationships()) {
        Relationship r = links.get(id);
        check(r!=null && p.relationshipTypes().contains(r.type()) && members.contains(r.source())
            && members.contains(r.target()), "Invalid relationship in view: "+id);
      }
    }
  }

  private static boolean valid(String s) { return s!=null && !s.isBlank(); }
  private static boolean strings(List<String> values) {
    return values!=null && values.stream().allMatch(ArchitectureRules::valid)
        && new HashSet<>(values).size()==values.size();
  }

  private static Set<String> ends(String id, Map<String,List<Relationship>> graph,
                                  Map<String,String> types, boolean reverse) {
    Set<String> found = new HashSet<>(), visited = new HashSet<>();
    Deque<String> queue = new ArrayDeque<>();
    queue.add(id);
    while (!queue.isEmpty()) {
      String next = queue.remove();
      if (!visited.add(next)) continue;
      for (var edge : graph.getOrDefault(next,List.of())) {
        String end = reverse ? edge.source() : edge.target();
        if (junction(types.get(end))) queue.add(end);
        else found.add(types.get(end));
      }
    }
    return found;
  }

  private static void direct(String a, String kind, String b) throws IOException {
    if (!allowed(a,kind,b,true)) throw new IOException(
        (allowed(a,kind,b,false) ? "Derived-only" : "Forbidden")+" relationship: "+a+" "+kind+" "+b);
  }

  public record Inference(String source, String type, String target, String rule,
                          boolean potential, List<String> evidence) {}

  /** One inference step on a named view. Suggestions never become authored facts. */
  static List<Inference> derive(ArchitectureContextService.Context view) {
    Map<String,String> types = new HashMap<>();
    for (Element e : view.elements()) if (!junction(e.type())) types.put(e.id(),e.type());
    Set<Inference> result = new LinkedHashSet<>();
    Set<List<String>> asserted = new HashSet<>();
    Map<String,List<Relationship>> incident = new LinkedHashMap<>();
    for (var r : view.relationships()) {
      if (!types.containsKey(r.source()) || !types.containsKey(r.target())) continue;
      asserted.add(List.of(r.source(),r.type(),r.target()));
      incident.computeIfAbsent(r.source(),k->new ArrayList<>()).add(r);
      incident.computeIfAbsent(r.target(),k->new ArrayList<>()).add(r);
    }
    if (incident.values().stream().mapToLong(g -> (long)g.size()*g.size()).sum()>500_000)
      throw new IllegalArgumentException("Narrow the view: too many inference pairs");
    for (var group : incident.values()) for (var x : group) for (var y : group) {
      if (x==y) continue;
      String a=x.source(), b=x.target(), c=y.target(), d=y.source(), s=x.type(), t=y.type();
      boolean structural=STRUCT.contains(s), dep=DEP.contains(t), dynamic=DYNAMIC.contains(t);
      boolean special=s.equals("Specialization"), other=STRUCT.contains(t)||dep||dynamic;
      class Emit {
        void add(String rule, String from, String kind, String to) {
          String via = a.equals(d) || a.equals(c) ? a : b;
          if (!from.equals(to) && !asserted.contains(List.of(from,kind,to))
              && permittedPath(types.get(from),types.get(via),types.get(to),kind)
              && allowed(types.get(from),kind,types.get(to),false))
            result.add(new Inference(from,kind,to,rule,rule.startsWith("P"),List.of(x.id(),y.id())));
        }
      }
      Emit emit = new Emit();
      if (b.equals(d)) {
        if (special && s.equals(t)) emit.add("DR1",a,s,c);
        if (structural && STRUCT.contains(t)) emit.add("DR2",a,weaker(STRUCT,s,t),c);
        if (structural && dep) emit.add("DR3",a,t,c);
        if (structural && dynamic) emit.add("DR5",a,t,c);
        if (s.equals("Triggering") && STRUCT.contains(t)) emit.add("DR7",a,s,c);
        if (s.equals("Triggering") && s.equals(t)) emit.add("DR8",a,s,c);
        if (special && other) emit.add("PDR1",a,t,c);
        if (DEP.contains(s) && dep) emit.add("PDR7",a,weaker(DEP,s,t),c);
        if (s.equals("Flow") && STRUCT.contains(t)) emit.add("PDR8",a,s,c);
        if (s.equals("Flow") && s.equals(t)) emit.add("PDR10",a,s,c);
      }
      if (b.equals(c)) {
        if (structural && dep) emit.add("DR4",d,t,a);
        if (structural && t.equals("Flow")) emit.add("DR6",d,t,a);
        if (special && other) emit.add("PDR2",d,t,a);
        if (structural && t.equals("Triggering")) emit.add("PDR11",d,t,a);
      }
      if (a.equals(d)) {
        if (special && other) emit.add("PDR3",b,t,c);
        if (structural && dep) emit.add("PDR6",b,t,c);
        if (structural && dynamic) emit.add("PDR9",b,t,c);
        if (types.get(a).equals("Grouping") && s.equals("Aggregation")
            && (t.equals("Realization") || t.equals("Assignment"))) emit.add("PDR12",b,t,c);
      }
      if (a.equals(c)) {
        if (special && other) emit.add("PDR4",d,t,b);
        if (structural && dep) emit.add("PDR5",d,t,b);
      }
    }
    return List.copyOf(result);
  }

  private static boolean passive(String type) {
    return Metamodel.TYPES.get(type).aspect()==Metamodel.Aspect.PASSIVE;
  }

  private static String domain(String type) {
    return switch(Metamodel.TYPES.get(type).domain()) {
      case MOTIVATION -> "M";
      case STRATEGY -> "S";
      case IMPLEMENTATION_MIGRATION -> "I";
      default -> "C";
    };
  }

  private static boolean permittedPath(String source,String via,String target,String kind) {
    String a=domain(source), b=domain(via), c=domain(target);
    boolean migration = a.equals("I") && (c.equals("M") || c.equals("S"));
    if (!b.equals(a) && !b.equals(c) && !(migration && b.equals("C"))) return false;
    if (migration && Set.of("Grouping","Location").contains(via)) return false;
    if (kind.equals("Association")) return true;
    if (kind.equals("Influence") && !c.equals("M")) return false;
    if (kind.equals("Access") && !passive(target)) return false;
    if (passive(source) && !kind.equals("Realization")
        && (passive(target) || !kind.equals("Influence"))) return false;
    if (!passive(source) && passive(target)
        && !Set.of("Access","Assignment").contains(kind)) return false;
    if (a.equals(c)) return true;
    if (c.equals("M")) return Set.of("Assignment","Realization","Influence").contains(kind);
    if (a.equals("M") || a.equals("S")) return false;
    if (c.equals("S") || c.equals("C")) return kind.equals("Realization");
    return kind.equals("Assignment");
  }

  private static String weaker(List<String> scale,String a,String b) {
    return scale.get(Math.min(scale.indexOf(a),scale.indexOf(b)));
  }
}
