package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;
import static dev.archcontext.service.TaskSources.present;
import dev.archcontext.service.ArchitectureContextService.Context;

import dev.archcontext.util.Json;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;

/** Stateless task context over a validated model. All budgets refer to serialized JSON text. */
public final class TaskContextService {
  public record Rule(String direction,int maxDepth) {}
  public record Query(String task,List<String> requirementIds,String specId,String repositoryId,
      String viewpoint,List<String> stakeholders,List<String> concerns,String detail,Integer maxDepth,
      Integer tokenBudget,String plateauId,List<String> domains,List<String> aspects,
      Map<String,Rule> traversal,Boolean includeDerived,String revision,String elementId,
      String budgetMode,String includeGuidelines,String includeChangeLog,Boolean includeArchitecture,
      Boolean includeEvidence,Boolean architectureOnly,Integer offset,Integer pageSize,String perspective,List<String> technologies,Boolean explainSelection,String governanceMode) {
    boolean strict() { return "strict".equals(budgetMode); }
    public Query {
      if (!present(task) || !List.of("implementation","design","analysis","testing","impact").contains(task))
        throw new IllegalArgumentException("Invalid task");
      requirementIds=values(requirementIds);
      if (requirementIds.isEmpty() || requirementIds.size()>32)
        throw new IllegalArgumentException("Supply 1..32 requirementIds");
      budgetMode=Objects.requireNonNullElse(budgetMode,"soft");
      boolean strict="strict".equals(budgetMode);
      includeGuidelines=Objects.requireNonNullElse(includeGuidelines,strict?"applicable":"all");
      includeChangeLog=Objects.requireNonNullElse(includeChangeLog,"none");
      architectureOnly=Boolean.TRUE.equals(architectureOnly);
      includeArchitecture=!Boolean.FALSE.equals(includeArchitecture);
      includeEvidence=!architectureOnly && !Boolean.FALSE.equals(includeEvidence);
      offset=Objects.requireNonNullElse(offset,0);
      if (!Set.of("soft","strict").contains(budgetMode) ||
          !Set.of("all","applicable","none").contains(includeGuidelines) ||
          !Set.of("none","all").contains(includeChangeLog) || (architectureOnly && !includeArchitecture) ||
          (pageSize!=null && (!strict || pageSize<1 || pageSize>500)) ||
          offset<0 || (offset>0 && (!strict || !present(revision))))
        throw new IllegalArgumentException("Invalid scope or pagination. Use strict mode and revision for subsequent pages");
      perspective=Objects.requireNonNullElse(perspective,architectureOnly && strict?"business-to-technical":"auto");
      governanceMode=Objects.requireNonNullElse(governanceMode,"complete");
      if (!Set.of("complete","paged").contains(governanceMode) ||
          governanceMode.equals("paged") && (!strict || architectureOnly))
        throw new IllegalArgumentException("Paged governance requires strict mode and governance enabled");
      if (!Set.of("auto","business","business-to-technical","technical","data","operational","impact","governance").contains(perspective))
        throw new IllegalArgumentException("Invalid perspective");
      technologies=values(technologies);
      explainSelection=Boolean.TRUE.equals(explainSelection);
      stakeholders=values(stakeholders);
      concerns=values(concerns);
      domains=values(domains);
      aspects=values(aspects);
      domains.forEach(Metamodel.Domain::valueOf);
      aspects.forEach(Metamodel.Aspect::valueOf);
      detail=Objects.requireNonNullElse(detail,"architecture");
      if (!List.of("overview","architecture","design","implementation","evidence").contains(detail))
        throw new IllegalArgumentException("Invalid detail");
      maxDepth=Objects.requireNonNullElse(maxDepth,3);
      tokenBudget=Objects.requireNonNullElse(tokenBudget,4096);
      if (maxDepth<0 || maxDepth>8 || tokenBudget<128 || tokenBudget>100000)
        throw new IllegalArgumentException("maxDepth 0..8, tokenBudget 128..100000");
      traversal=traversal==null?Map.of():new TreeMap<>(traversal);
      for (var entry : traversal.entrySet()) {
        Rule rule=entry.getValue();
        if (!Metamodel.LINKS.contains(entry.getKey()) || rule==null || !present(rule.direction())
            || !Set.of("incoming","outgoing","both").contains(rule.direction())
            || rule.maxDepth()<1 || rule.maxDepth()>8)
          throw new IllegalArgumentException("Invalid traversal rule: "+entry.getKey());
      }
    }

    private static List<String> values(List<String> strings) {
      if (strings==null) return List.of();
      if (strings.stream().anyMatch(s->!present(s))) throw new IllegalArgumentException("Empty selector");
      return List.copyOf(new TreeSet<>(strings));
    }
  }

  public Map<String,Object> run(Path root,String operation,Map<String,Object> args) throws IOException {
    if (!Set.of("get_task_context","assess_context","explain_context","expand_context","analyze_impact")
        .contains(operation)) throw new IllegalArgumentException("Unknown task operation");
    var params=new TreeMap<>(args);
    if ("analyze_impact".equals(operation)) params.put("task","impact");
    Query q=Json.MAPPER.convertValue(params,Query.class);
    boolean expand=operation.equals("expand_context");
    if (expand && (!present(q.revision()) || !present(q.elementId())))
      throw new IllegalArgumentException("Expansion requires revision and elementId");
    var origins=new TreeMap<String,String>();
    Manifest manifest=new WorkspaceFormatService().read(root,origins);
    var graph=manifest.architecture();
    Context model=new ArchitectureContextService().model(root,manifest);
    TaskGraph g=new TaskGraph(model,graph,q);
    TaskSources sources=new TaskSources(root,model,g,q);
    var dependencies=new TreeSet<>(g.paths.keySet());
    dependencies.addAll(g.selected.keySet());
    var selectedNodes=g.paths.keySet().stream().map(g.nodes::get).toList();
    var profiles=selectedNodes.stream().map(Element::profile).filter(Objects::nonNull).toList();
    String revision=digest(List.of(selectedNodes,g.selected,g.skippedLinks,g.viewpoints().isEmpty()?List.of():g.points,
        graph.profiles().stream().filter(p->profiles.contains(p.id())).toList(),
        graph.impacts().stream().filter(i->g.roots.contains(i.requirementId())).toList(),
        model.provenance().stream().filter(p->dependencies.contains(p.elementId())).toList(),
        dependencies.stream().map(id->origins.getOrDefault(id,"")).toList(),
        sources.revisionInputs,
        q.explainSelection()?g.excluded:List.of(),q.perspective(),q.technologies(),q.explainSelection(),q.governanceMode(),q.governanceMode().equals("paged")?q.detail():"",
        Arrays.asList(q.task(),q.requirementIds(),q.specId(),q.repositoryId(),q.viewpoint(),
            q.stakeholders(),q.concerns(),q.maxDepth(),q.plateauId(),q.domains(),q.aspects(),q.traversal(),q.budgetMode(),q.includeGuidelines(),q.architectureOnly(),q.includeArchitecture(),q.includeEvidence(),q.includeChangeLog(),q.includeDerived())));
    if (q.offset()>0 && (expand || q.elementId()!=null || operation.equals("assess_context")))
      throw new IllegalArgumentException("This operation has no continuation");
    if (q.revision()!=null && !revision.equals(q.revision()))
      throw new IllegalArgumentException("Context changed. Refresh get_task_context before expanding.");
    if (q.elementId()!=null && !(expand || operation.equals("explain_context")))
      throw new IllegalArgumentException("elementId is for expand_context or explain_context");
    if (q.elementId()!=null && !g.paths.containsKey(q.elementId()))
      throw new IllegalArgumentException("Element outside task scope: "+q.elementId());

    var result=new LinkedHashMap<String,Object>();
    result.put("revision",revision);
    result.put("task",q.task());
    if (!"auto".equals(q.perspective())) result.put("perspective",q.perspective());
    if (q.explainSelection()) sources.detailItems.addAll(g.excluded);
    result.put("viewpoints",g.viewpoints());
    if (expand) {
      result.put("expandedElement",q.elementId());
      result.put("entityRevision",digest(g.nodes.get(q.elementId())));
    }
    if (!q.includeArchitecture() && (expand || operation.equals("explain_context")))
      throw new IllegalArgumentException("Expansion and paths require architecture");
    if (q.plateauId()!=null) result.put("plateauId",q.plateauId());
    var impacts=graph.impacts().stream().filter(i->g.roots.contains(i.requirementId()))
        .filter(i->q.plateauId()==null || g.paths.containsKey(i.goalId())).toList();
    assess(g,sources,q,impacts);
    result.put("coverage",sources.gaps.isEmpty()?"checks-passed":"incomplete");
    result.put("gaps",sources.gaps);
    if (q.architectureOnly() || q.includeGuidelines().equals("none")) {
      result.put("governanceScope",q.architectureOnly()?"architecture-only":"guidelines-excluded");
      result.put("coverage","incomplete");
    }
    result.put("roots",g.roots);
    result.put("selectedCount",g.paths.size());
    if (!g.skippedLinks.isEmpty()) result.put("unsupportedLinkEndpoints",g.skippedLinks);
    if (operation.equals("assess_context")) return finish(result,q);
    if (operation.equals("explain_context")) {
      int remaining=q.strict()?Integer.MAX_VALUE:q.tokenBudget()*3-size(result)-180;
      var reasons=new LinkedHashMap<String,Object>();
      for (String id : g.paths.keySet()) {
        if (q.elementId()!=null && !id.equals(q.elementId())) continue;
        var path=path(g,id);
        int cost=size(Map.of(id,path));
        if (q.elementId()==null && !g.roots.contains(id) && cost>remaining) continue;
        reasons.put(id,path);
        remaining-=cost;
      }
      result.put("explicitPaths",reasons);
      if (q.elementId()==null) result.put("omittedCount",g.paths.size()-reasons.size());
      result.put("policy",q.traversal().isEmpty()?q.task():q.traversal());
      result.put("maxDepth",q.maxDepth());
      if (q.elementId()!=null) {
        var ids=path(g,q.elementId());
        result.put("steps",ids.stream().map(g.selected::get).filter(Objects::nonNull).toList());
        result.put("sources",ids.stream().map(origins::get).filter(Objects::nonNull).distinct().toList());
      }
      if (!q.includeEvidence()) result.remove("sources");
      if (q.strict() && q.elementId()==null) return ContextPages.paths(result,q,reasons);
      return finish(result,q);
    }

    if (!q.architectureOnly()) {
      if ("paged".equals(q.governanceMode()) && !expand) {
        var items=governanceItems(sources.rules);
        result.put("governance",items);
        result.put("governanceScope","paged");
        result.put("governanceTotal",items.size());
        result.put("coverage","incomplete");
      } else result.put("governance",q.strict()?compact(sources.rules):sources.rules);
    }
    if (q.task().equals("impact") && q.includeEvidence()) {
      result.put("measurements",impacts.stream().map(i->{
        if (q.detail().equals("evidence") || i.observations().isEmpty()) return i;
        return new Impact(i.id(),i.requirementId(),i.goalId(),i.metric(),i.unit(),i.baseline(),i.target(),
            List.of(i.observations().getLast()),i.specId(),i.implementation());
      }).toList());
      result.put("observationScope",q.detail().equals("evidence")?"history":"latest");
      result.put("attribution","Observations alone do not establish causation");
    }
    var required=new LinkedHashSet<>(g.roots);
    for (String id : g.paths.keySet()) {
      if (g.nodes.get(id).type().equals("Principle") || (expand && id.equals(q.elementId())))
        addPath(g,id,required);
    }
    var elements=new ArrayList<Object>();
    var links=new ArrayList<Relationship>();
    var provenance=new ArrayList<ArchitectureContextService.Provenance>();
    result.put("elements",elements);
    result.put("relationships",links);
    result.put("provenance",provenance);
    var files=new LinkedHashMap<String,String>();
    result.put("sourceFiles",files);
    Map<String,List<ArchitectureContextService.Provenance>> docs=new HashMap<>();
    model.provenance().forEach(p->docs.computeIfAbsent(p.elementId(),k->new ArrayList<>()).add(p));
    var included=new LinkedHashSet<String>();
    var omitted=new ArrayList<String>();
    var order=new LinkedHashSet<>(required);
    order.addAll(g.paths.keySet());
    result.put("omittedCount",0);
    result.put("available",omitted);
    int remaining=q.strict()?Integer.MAX_VALUE:q.tokenBudget()*3-size(result)-180;
    for (String id : order) {
      Element e=g.nodes.get(id);
      var step=g.paths.get(id);
      boolean full=g.roots.contains(id) || e.type().equals("Principle") || (expand && id.equals(q.elementId()))
          || (!q.detail().equals("overview") && Metamodel.TYPES.get(e.type()).domain()==Metamodel.Domain.MOTIVATION)
          || (List.of("design","implementation","evidence").contains(q.detail())
              && (sources.primary.contains(id) || e.type().endsWith("Interface") || e.type().equals("Service")
                  || (step.depth()==1 && step.edge().type().equals("Realization") && q.repositoryId()==null)));
      Object node=full?e:Map.of("id",id,"type",e.type(),"name",e.name(),"detail","summary");
      var refs=q.includeEvidence()?docs.getOrDefault(id,List.of()):List.<ArchitectureContextService.Provenance>of();
      int cost=size(node)+size(refs)+(step.edge()==null?0:size(step.edge()))+4;
      var fileRefs=new LinkedHashMap<String,String>();
      if (origins.containsKey(id)) fileRefs.put(id,origins.get(id));
      if (step.edge()!=null && origins.containsKey(step.edge().id()))
        fileRefs.put(step.edge().id(),origins.get(step.edge().id()));
      if (!q.includeEvidence()) fileRefs.clear();
      cost+=size(fileRefs);
      if (!required.contains(id) && (expand || !included.contains(step.from()) || cost>remaining)) {
        if (omitted.size()<10 && remaining>size(id)+8) {
          omitted.add(id);
          remaining-=size(id)+1;
        }
        continue;
      }
      remaining-=cost;
      included.add(id);
      files.putAll(fileRefs);
      elements.add(node);
      provenance.addAll(refs);
      if (step.edge()!=null) links.add(step.edge());
    }
    result.put("omittedCount",g.paths.size()-included.size());
    if (!expand && included.size()<g.paths.size()) result.put("coverage","incomplete");
    var edgeIds=new HashSet<String>();
    links.forEach(r->edgeIds.add(r.id()));
    for (var r : g.selected.values()) {
      if (edgeIds.contains(r.id()) || !included.contains(r.source()) || !included.contains(r.target())) continue;
      int cost=size(r)+size(Map.of(r.id(),origins.get(r.id())))+1;
      if (cost<=remaining) {
        if (q.includeEvidence()) files.put(r.id(),origins.get(r.id()));
        links.add(r);
        remaining-=cost;
      }
    }
    result.put("omittedRelationshipCount",g.selected.size()-links.size());
    if (!expand && links.size()<g.selected.size()) result.put("coverage","incomplete");
    if ((!sources.detailItems.isEmpty() && !q.architectureOnly() || q.explainSelection() && !g.excluded.isEmpty()) && !expand) {
      var details=new ArrayList<Object>();
      for (Object item : q.architectureOnly()?g.excluded:sources.detailItems) {
        int cost=size(item)+1;
        if (cost+64<=remaining) { details.add(item); remaining-=cost; }
      }
      result.put("details",details);
      result.put("omittedDetailCount",sources.detailItems.size()-details.size());
      remaining-=64;
    }
    if (Boolean.TRUE.equals(q.includeDerived())) {
      var context=new Context("4",included.stream().map(g.nodes::get).toList(),links,provenance);
      var facts=InferenceEngine.derive(context,8,false);
      var retained=new ArrayList<ArchitectureRules.Inference>();
      for (var fact : facts) {
        int cost=size(fact)+1;
        if (remaining<cost+64) break;
        retained.add(fact);
        remaining-=cost;
      }
      result.put("derived",retained);
      result.put("omittedDerivedCount",facts.size()-retained.size());
    }
    if (!q.includeEvidence()) {
      result.remove("provenance");
      result.remove("sourceFiles");
    }
    if (!q.includeArchitecture())
      for (var key : List.of("elements","relationships","provenance","sourceFiles","derived","available",
           "omittedCount","omittedRelationshipCount","omittedDerivedCount")) result.remove(key);
    if (q.strict() && !expand) return ContextPages.briefing(result,q,required);
    return finish(result,q);
  }

  private static void assess(TaskGraph g,TaskSources s,Query q,List<Impact> impacts) {
    if (!g.skippedLinks.isEmpty()) s.gaps.add("unsupported-link-endpoints");
    for (String id : g.roots) {
      var spec=s.documents.get(s.specByRoot.getOrDefault(id,""));
      var reachable=g.reachable(id);
      if (spec!=null) {
        String original=s.specByRoot.get(id);
        if (!present(g.nodes.get(id).documentation())) s.gaps.add("description:"+id);
        if (q.repositoryId()!=null && !spec.repositoryChanges().isEmpty()
            && spec.repositoryChanges().stream().noneMatch(c->q.repositoryId().equals(c.repositoryId())
              && (c.requirements().isEmpty() || c.requirements().contains(g.nodes.get(id).name()))))
          s.gaps.add("repository-assignment:"+original+":"+g.nodes.get(id).name());
      }
      if ((spec==null || !present(spec.businessGoal())) &&
          reachable.stream().noneMatch(k->g.nodes.get(k).type().equals("Goal")))
        s.gaps.add("goal:"+id);
      if (Set.of("implementation","testing","design").contains(q.task())) {
        if (spec==null)
          s.gaps.add("acceptance:"+id);
        if (g.selected.values().stream().noneMatch(r->r.target().equals(id) && r.type().equals("Realization")))
          s.gaps.add("realization:"+id);
        if (spec==null || spec.repositoryChanges().stream()
            .filter(c->q.repositoryId()==null || q.repositoryId().equals(c.repositoryId()))
            .filter(c->c.requirements().isEmpty() || c.requirements().contains(g.nodes.get(id).name()))
            .noneMatch(c->!c.contractsConsumed().isEmpty() || !c.contractsProvided().isEmpty()))
          s.gaps.add("verify-contracts:"+id);
      }
      if (q.task().equals("impact") && impacts.stream().noneMatch(i->i.requirementId().equals(id)
          && !i.observations().isEmpty())) s.gaps.add("observations:"+id);
    }
  }

  private static void addPath(TaskGraph g,String id,Set<String> ids) {
    var step=g.paths.get(id);
    if (step.from()!=null) addPath(g,step.from(),ids);
    ids.add(id);
  }

  private static List<String> path(TaskGraph g,String id) {
    var chain=new LinkedList<String>();
    while (id!=null) {
      chain.addFirst(id);
      var step=g.paths.get(id);
      if (step.edge()!=null) chain.addFirst(step.edge().id());
      id=step.from();
    }
    return chain;
  }

  private static final com.fasterxml.jackson.databind.ObjectMapper COMPACT=Json.MAPPER.copy()
      .setSerializationInclusion(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY);
  private static Object compact(Object value) {
    return COMPACT.convertValue(value,Object.class);
  }

  // Only an explicitly paged briefing can split governance. Repeat ownership
  // on each record so a continuation remains attributable to its spec.
  private static List<Object> governanceItems(List<Object> rules) {
    var items=new ArrayList<Object>();
    for (Object raw:rules) {
      var rule=(Map<?,?>)compact(raw);
      if (!rule.containsKey("spec")) { items.add(rule); continue; }
      for (var entry:rule.entrySet()) {
        String field=entry.getKey().toString();
        if (field.equals("spec")) continue;
        if (entry.getValue() instanceof List<?> records) {
          for (var value:records) items.add(Map.of("spec",rule.get("spec"),field,List.of(value)));
        } else items.add(Map.of("spec",rule.get("spec"),field,entry.getValue()));
      }
    }
    return items;
  }

  private static String digest(Object value) {
    return WorkspaceState.hash(WorkspaceState.canonical(Json.MAPPER.convertValue(value,Object.class)));
  }

  private static int size(Object o) { return Json.write(o).getBytes(StandardCharsets.UTF_8).length; }

  static Map<String,Object> finish(Map<String,Object> result,Query q) {
    if (measure(result,q)<=q.tokenBudget() || !q.strict()) return result;
    var error=new LinkedHashMap<String,Object>();
    int minimum=minimum(result);
    error.put("status","insufficient_budget");
    error.put("estimatedMinimumBudget",minimum);
    if (minimum>100000) error.put("narrowScope",true);
    error.put("revision",result.get("revision"));
    if (q.offset()>0) error.put("offset",q.offset());
    measure(error,q);
    return error;
  }

  // Solve the width of both numeric fields against the successful response.
  // Never toggle the boolean inside the fixed point: false takes one more byte.
  static int minimum(Map<String,Object> result) {
    var probe=new LinkedHashMap<>(result);
    int budget=128;
    while (true) {
      int needed=estimate(probe,budget,false);
      if (needed<=budget) return budget;
      budget=needed;
    }
  }

  private static int estimate(Map<String,Object> result,int budget,boolean exceeded) {
    result.put("tokenBudget",budget);
    result.put("budgetExceeded",exceeded);
    int tokens=0;
    while (true) {
      result.put("estimatedTokens",tokens);
      int next=(size(result)+2)/3;
      if (next==tokens) return tokens;
      tokens=next;
    }
  }

  static int measure(Map<String,Object> result,Query q) {
    int cost=estimate(result,q.tokenBudget(),false);
    if (cost>q.tokenBudget() && !q.strict()) return estimate(result,q.tokenBudget(),true);
    return cost;
  }
}
