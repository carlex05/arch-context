package dev.archcontext.service;

import dev.archcontext.domain.Models.*;
import dev.archcontext.service.ArchitectureContextService.Context;
import dev.archcontext.yaml.YamlMapper;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** SDD scope is evidence of assignment, never an inferred Realization relationship. */
final class TaskSources {
  private final YamlMapper yaml=new YamlMapper();
  private final Path dir;
  private final Set<String> repos=new TreeSet<>(), specs=new TreeSet<>(), decisions=new TreeSet<>();
  private final Map<String,Set<String>> selected=new TreeMap<>();
  final List<Object> rules=new ArrayList<>();
  final Set<String> gaps=new TreeSet<>();
  final Map<String,String> specByRoot=new TreeMap<>();
  final Map<String,Spec> documents=new TreeMap<>();
  final Set<String> primary=new TreeSet<>();
  final List<Object> detailItems=new ArrayList<>();
  final List<Object> revisionInputs=new ArrayList<>();

  TaskSources(Path root,Context model,TaskGraph graph,TaskContextService.Query q) throws IOException {
    dir=root.resolve(WorkspaceService.DIR);
    for (var p : model.provenance()) if (graph.roots.contains(p.elementId()) && p.sourceId()!=null && p.specId()!=null)
      selected.computeIfAbsent(p.specId(),k->new TreeSet<>()).add(p.sourceId());
    for (var p : model.provenance()) {
      if (!graph.roots.contains(p.elementId()) || p.specId()==null) continue;
      specByRoot.put(p.elementId(),p.specId());
      specs.add(p.specId());
      if (!documents.containsKey(p.specId())) {
        Spec s=yaml.read(dir.resolve(p.document())).spec;
        if (s==null || !p.specId().equals(s.id())) throw new IOException("Spec changed during selection");
        documents.put(s.id(),s);
        addSpec(s,q);
      }
    }
    var repositories=new RepositoryService().list(root);
    revisionInputs.add(repositories);
    if (q.repositoryId()!=null) {
      if (repositories.stream().noneMatch(r->r.id().equals(q.repositoryId())))
        throw new IllegalArgumentException("Unknown repository: "+q.repositoryId());
      repos.add(q.repositoryId());
    }
    for (var repo : repositories) {
      if (!repos.contains(repo.id())) continue;
      for (var component : repo.components()) {
        String projected=ArchitectureContextService.projectedId("component:"+repo.id(),component.id());
        if (graph.paths.containsKey(projected)) primary.add(projected);
      }
    }
    revisionInputs.add(documents);
    if (Files.isRegularFile(dir.resolve("solution.yaml"))) {
      var solution=yaml.read(dir.resolve("solution.yaml"));
      revisionInputs.add(solution);
      if (solution.solution!=null && !q.detail().equals("overview")) {
        StringBuilder text=new StringBuilder();
        for (String id : graph.roots) {
          var rootElement=graph.nodes.get(id);
          text.append(rootElement.name()).append(' ').append(text(rootElement.documentation(),"")).append(' ');
        }
        for (var term : solution.solution.glossary()) {
          if (!present(term.term())) continue;
          var names=new ArrayList<>(term.aliases());
          names.add(term.term());
          if (names.stream().filter(TaskSources::present).anyMatch(name->java.util.regex.Pattern.compile(
              "(?iu)(?<![\\p{L}\\p{N}])"+java.util.regex.Pattern.quote(name)+"(?![\\p{L}\\p{N}])")
              .matcher(text).find())) detailItems.add(Map.of("glossary",term));
        }
      }
      if (solution.principles!=null) for (var p : solution.principles)
        if (p.appliesTo().isEmpty() || p.appliesTo().contains("*") || !Collections.disjoint(repos,p.appliesTo()))
          rules.add(Map.of("principle",p));
    }
    for (Path file : files("guidelines")) {
      var g=yaml.read(file).guideline;
      if (g==null) continue;
      revisionInputs.add(g);
      if (q.includeGuidelines().equals("none") || q.architectureOnly()) continue;
      if (q.includeGuidelines().equals("applicable") && !g.relatedSpecs().isEmpty()
          && !intersects(specs,g.relatedSpecs())) continue;
      var a=g.appliesTo();
      boolean global=a==null || ((a.repositoryIds().isEmpty() || a.repositoryIds().contains("*"))
          && a.languages().isEmpty() && a.repositoryTypes().isEmpty());
      if (!global && repositories.stream().noneMatch(r->repos.contains(r.id()) && matches(a,r))) continue;
      decisions.addAll(g.relatedAdrs());
      for (var rule : g.rules())
        rules.add(Map.of("guideline",g.id(),"rule",text(rule.id(),"unidentified"),"text",text(rule.statement(),rule.description())));
    }
    for (Path file : files("adrs")) {
      Adr adr=yaml.read(file).adr;
      if (adr==null) continue;
      revisionInputs.add(adr);
      boolean linked=decisions.remove(adr.id());
      if (!linked && q.strict() && adr.relatedSpecs()!=null && !adr.relatedSpecs().isEmpty() && !intersects(specs,adr.relatedSpecs())) continue;
      if (!linked && !intersects(repos,adr.affectedRepositories()) && !intersects(specs,adr.relatedSpecs())) continue;
      if (!"accepted".equalsIgnoreCase(adr.status()) || present(adr.supersededBy())) {
        if (linked) gaps.add("verify-adr:"+adr.id());
        continue;
      }
      if (!present(adr.decision())) gaps.add("missing-decision:"+adr.id());
      rules.add(Map.of("adr",adr.id(),"decision",text(adr.decision(),"")));
      if (q.includeEvidence() && q.detail().equals("evidence")) detailItems.add(Map.of("adr",adr.id(),
          "context",text(adr.context(),""),"consequences",Objects.requireNonNullElse(adr.consequences(),List.of())));
    }
    decisions.forEach(id->gaps.add("missing-adr:"+id));
  }

  private void addSpec(Spec s,TaskContextService.Query q) {
    if (present(s.supersededBy()) || Set.of("obsolete","superseded","deprecated","cancelled","archived")
        .contains(text(s.status(),"").toLowerCase(Locale.ROOT)))
      throw new IllegalArgumentException("Inactive spec: "+s.id());
    var selectedRequirements=selected.getOrDefault(s.id(),Set.of());
    var scoped=s.repositoryChanges().stream().filter(c->!q.strict() || c.requirements().isEmpty()
        || !Collections.disjoint(c.requirements(),selectedRequirements)).toList();
    if (q.repositoryId()==null) {
      for (String repo : s.affectedRepositories())
        if (s.repositoryChanges().stream().noneMatch(c->repo.equals(c.repositoryId()))) repos.add(repo);
      scoped.forEach(c->repos.add(c.repositoryId()));
    } else if (!s.affectedRepositories().contains(q.repositoryId())
        && s.repositoryChanges().stream().noneMatch(c->q.repositoryId().equals(c.repositoryId())))
      throw new IllegalArgumentException("Repository outside spec scope: "+q.repositoryId());
    var changes=scoped.stream().filter(c->q.repositoryId()==null
        || q.repositoryId().equals(c.repositoryId())).toList();
    Set<String> assigned=new TreeSet<>();
    for (var change : changes) assigned.addAll(change.acceptanceCriteria());
    var criteria=s.acceptanceCriteria().stream().filter(AcceptanceCriterion::implementable)
        .filter(c->(!q.strict() && q.repositoryId()==null) || assigned.isEmpty() || assigned.contains(c.id())).toList();
    if (Set.of("implementation","design","testing").contains(q.task()) &&
        criteria.stream().noneMatch(c->present(c.description()))) gaps.add("acceptance:"+s.id());
    var constraints=s.structuredConstraints().stream().filter(Constraint::implementable).toList();
    var nfr=s.nonFunctionalRequirements().stream().filter(Requirement::implementable).toList();
    Map<String,Object> scope=new LinkedHashMap<>();
    scope.put("spec",s.id());
    if ("all".equals(q.includeChangeLog()))
      for (var entry : s.changeLog()) detailItems.add(Map.of("spec",s.id(),"change",entry));
    scope.put("goal",s.businessGoal());
    if (List.of("implementation","evidence").contains(q.detail()))
      for (var component : s.affectedComponents())
        if (q.repositoryId()==null || q.repositoryId().equals(component.repositoryId()))
          detailItems.add(Map.of("spec",s.id(),"affectedComponent",component));
    if (!s.constraints().isEmpty()) scope.put("constraints",s.constraints());
    if (!constraints.isEmpty()) scope.put("structuredConstraints",constraints);
    if (!nfr.isEmpty()) scope.put("nonFunctional",nfr);
    if (!s.outOfScope().isEmpty()) scope.put("excluded",s.outOfScope());
    if (!criteria.isEmpty()) {
      if (q.task().equals("analysis") || q.task().equals("impact")) {
        if (q.strict()) for (var item : criteria) detailItems.add(Map.of("spec",s.id(),"acceptance",List.of(item)));
        else detailItems.add(Map.of("spec",s.id(),"acceptance",criteria));
      }
      else scope.put("acceptance",criteria);
    }
    if (!changes.isEmpty()) scope.put("repositoryChanges",changes);
    if (!s.openQuestions().isEmpty()) {
      scope.put("openQuestions",s.openQuestions());
      gaps.add("open-questions:"+s.id());
    }
    rules.add(scope);
    var linked=new TreeSet<>(s.relatedAdrs());
    for (var link : s.relatedAdrLinks()) {
      if (link.active()) linked.add(link.adrId());
      else linked.remove(link.adrId());
    }
    decisions.addAll(linked);
    for (var req : s.functionalRequirements())
      if ((!q.strict() || selectedRequirements.contains(req.id())) && req.implementable() && present(req.relatedAdr())) decisions.add(req.relatedAdr());
    for (var req : nfr) if (present(req.relatedAdr())) decisions.add(req.relatedAdr());
    for (var c : criteria) if (present(c.relatedAdr())) decisions.add(c.relatedAdr());
    for (var c : constraints) if (present(c.relatedAdr())) decisions.add(c.relatedAdr());
  }

  private List<Path> files(String folder) throws IOException {
    Path base=dir.resolve(folder);
    if (!Files.isDirectory(base)) return List.of();
    try (var stream=Files.list(base)) {
      return stream.filter(WorkspaceFormatService::isYaml).sorted().toList();
    }
  }

  private static boolean intersects(Set<String> ids,List<String> values) {
    return values!=null && (values.contains("*") || !Collections.disjoint(ids,values));
  }

  private static boolean matches(AppliesTo a,RepositoryDefinition r) {
    return (a.repositoryIds().isEmpty() || a.repositoryIds().contains("*") || a.repositoryIds().contains(r.id()))
        && (a.languages().isEmpty() || r.language()!=null && a.languages().contains(r.language()))
        && (a.repositoryTypes().isEmpty() || r.type()!=null && a.repositoryTypes().contains(r.type()));
  }

  static boolean present(String s) { return s!=null && !s.isBlank(); }
  static String text(String s,String fallback) { return present(s)?s:Objects.toString(fallback,""); }
}
