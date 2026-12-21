package dev.archcontext.service;

import dev.archcontext.domain.Models.*;
import dev.archcontext.service.WorkspaceFormatService.*;
import dev.archcontext.yaml.YamlMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Initial, deliberately limited ArchiMate 4 semantic profile. Legacy SDD documents are
 * the source of their projected concepts; do not duplicate or silently infer realization.
 */
public final class ArchitectureContextService {
  // A conservative subset, not a claim of full C260 language/tool conformance.
  static final Set<String> TYPES = Metamodel.TYPES.keySet();
  private final YamlMapper yaml = new YamlMapper();

  public record Provenance(String elementId, String document, String sourceId, String specId) {}
  public record Context(String metamodelVersion, List<Element> elements,
                        List<Relationship> relationships, List<Provenance> provenance) {}

  public void validate(Path root, Manifest manifest) throws IOException {
    model(root, manifest);
  }

  public Context forSpec(Path root, String specId) throws IOException {
    Context all = model(root, new WorkspaceFormatService().read(root));
    Set<String> ids = new LinkedHashSet<>();
    for (Provenance p : all.provenance())
      if (Objects.equals(specId, p.specId())) ids.add(p.elementId());
    if (ids.isEmpty()) throw new IllegalArgumentException("No architecture context for spec: " + specId);
    return select(all, ids);
  }

  public Context forElement(Path root, String elementId) throws IOException {
    Context all = model(root, new WorkspaceFormatService().read(root));
    if (all.elements().stream().noneMatch(e -> e.id().equals(elementId)))
      throw new IllegalArgumentException("Unknown architecture element: " + elementId);
    return select(all, Set.of(elementId));
  }

  public Context forView(Path root, String id) throws IOException {
    Manifest manifest = new WorkspaceFormatService().read(root);
    Context all = model(root, manifest);
    View view = manifest.architecture().views().stream().filter(v -> id.equals(v.id()))
        .findFirst().orElseThrow(() -> new IllegalArgumentException("Unknown view: " + id));
    return new Context(all.metamodelVersion(),
        all.elements().stream().filter(e -> view.elements().contains(e.id())).toList(),
        all.relationships().stream().filter(r -> view.relationships().contains(r.id())).toList(),
        all.provenance().stream().filter(p -> view.elements().contains(p.elementId())).toList());
  }

  public List<ArchitectureRules.Inference> derive(Path root, String id) throws IOException {
    return derive(root,id,8,true);
  }

  public List<ArchitectureRules.Inference> derive(Path root,String id,int depth,boolean potential)
      throws IOException {
    return InferenceEngine.derive(forView(root,id),depth,potential);
  }

  public List<Impact> businessImpact(Path root,String elementId) throws IOException {
    Manifest manifest = new WorkspaceFormatService().read(root);
    var all=model(root,manifest);
    if (all.elements().stream().noneMatch(e -> e.id().equals(elementId)))
      throw new IllegalArgumentException("Unknown element: "+elementId);
    return manifest.architecture().impacts().stream()
        .filter(i -> elementId.equals(i.goalId()) || elementId.equals(i.requirementId())).toList();
  }

  public Context neighborhood(Path root,String id,int depth) throws IOException {
    if (depth<0 || depth>8) throw new IllegalArgumentException("maxDepth must be 0..8");
    var all=model(root,new WorkspaceFormatService().read(root));
    var seed=all.elements().stream().filter(e -> id.equals(e.id())).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Unknown element: "+id));
    Context result=new Context(all.metamodelVersion(),List.of(seed),List.of(),
        all.provenance().stream().filter(p -> id.equals(p.elementId())).toList());
    Set<String> ids=new HashSet<>(Set.of(id));
    for (int step=0;step<depth;step++) {
      result=select(all,ids);
      int before=ids.size();
      result.elements().forEach(e -> ids.add(e.id()));
      result.relationships().forEach(r -> ids.add(r.id()));
      if (before==ids.size()) break;
    }
    return result;
  }

  private Context select(Context all, Set<String> seeds) {
    Set<String> ids = new LinkedHashSet<>(seeds);
    List<Relationship> edges = all.relationships().stream()
        .filter(r -> seeds.contains(r.source()) || seeds.contains(r.target())).toList();
    for (Relationship edge : edges) {
      ids.add(edge.source());
      ids.add(edge.target());
    }
    // Include endpoints of links to other links, without expanding unrelated neighbors.
    Set<String> edgeIds = new HashSet<>();
    edges.forEach(r -> edgeIds.add(r.id()));
    boolean expanded;
    do {
      expanded = false;
      for (Relationship r : all.relationships()) {
        if (ids.contains(r.id()) && edgeIds.add(r.id())) {
          ids.add(r.source());
          ids.add(r.target());
          expanded = true;
        }
      }
    } while (expanded);
    return new Context(all.metamodelVersion(),
        all.elements().stream().filter(e -> ids.contains(e.id())).toList(),
        all.relationships().stream().filter(r -> edgeIds.contains(r.id())).toList(),
        all.provenance().stream().filter(p -> ids.contains(p.elementId())).toList());
  }

  Context model(Path root, Manifest manifest) throws IOException {
    return model(root,manifest,new RepositoryService().list(root));
  }

  Context model(Path root, Manifest manifest, List<RepositoryDefinition> repositories) throws IOException {
    List<Element> elements = new ArrayList<>(manifest.architecture().elements());
    List<Relationship> relationships = new ArrayList<>(manifest.architecture().relationships());
    List<Provenance> sources = new ArrayList<>();
    Path dir = root.resolve(WorkspaceService.DIR);
    Path solution = dir.resolve("solution.yaml");
    if (Files.isRegularFile(solution)) {
      var document = yaml.read(solution);
      if (document.principles != null)
        for (Principle principle : document.principles)
          projected(elements, sources, "principle", principle.id(), "Principle", principle.title(),
              principle.description(), "solution.yaml", null);
    }
    // Only explicit ArchiMate type names qualify. A repository does not imply a deployed application.
    Map<List<String>,String> componentIds = new HashMap<>();
    for (RepositoryDefinition repo : repositories) {
      for (Component component : repo.components()) {
        String type = projectionType(component);
        if (type == null) {
          if (!blank(component.archimateType())) throw new IOException("Invalid archimateType on "+component.id());
          continue;
        }
        if (blank(repo.id())) throw new IOException("Missing repository id");
        projected(elements, sources, "component:" + repo.id(), component.id(), type,
            component.name(), component.description(), "repositories.yaml", null);
        componentIds.put(List.of(repo.id(),component.id()),elements.getLast().id());
      }
    }
    Path specs = dir.resolve("specs");
    if (Files.isDirectory(specs)) {
      try (var stream = Files.list(specs)) {
        for (Path path : stream.filter(WorkspaceFormatService::isYaml).sorted().toList()) {
          Spec spec = yaml.read(path).spec;
          if (spec == null) continue;
          if (blank(spec.id())) throw new IOException("Missing spec id in " + path);
          String source = "specs/" + path.getFileName();
          for (ComponentRef ref : spec.affectedComponents()) {
            if (blank(ref.repositoryId()) || blank(ref.componentId())) continue;
            String id = componentIds.get(List.of(ref.repositoryId(),ref.componentId()));
            if (id!=null) sources.add(new Provenance(id,source,ref.componentId(),spec.id()));
          }
          if (!blank(spec.businessGoal()))
            projected(elements, sources, "goal:" + spec.id(), spec.id(), "Goal",
                spec.title(), spec.businessGoal(), source, spec.id());
          for (Requirement req : spec.functionalRequirements())
            requirement(elements, sources, spec, req, "functional", source);
          for (Requirement req : spec.nonFunctionalRequirements())
            requirement(elements, sources, spec, req, "nonfunctional", source);
        }
      }
    }
    Set<String> ids = new HashSet<>();
    for (Element element : elements) {
      if (element == null || blank(element.id()) || blank(element.name())
          || blank(element.type()) || !TYPES.contains(element.type()))
        throw new IOException("Invalid or unsupported ArchiMate 4 element: " + element);
      if (!ids.add(element.id())) throw new IOException("Duplicate architecture element: " + element.id());
    }
    ArchitectureRules.validate(elements, relationships, manifest.architecture());
    return new Context(WorkspaceFormatService.METAMODEL_VERSION, List.copyOf(elements),
        List.copyOf(relationships), List.copyOf(sources));
  }

  private void requirement(List<Element> elements, List<Provenance> sources,
      Spec spec, Requirement requirement, String category, String source) throws IOException {
    if (requirement == null || blank(requirement.id()))
      throw new IOException("Missing requirement id in " + source);
    if (!requirement.implementable()) return;
    projected(elements, sources, "requirement:" + spec.id() + ":" + category,
        requirement.id(), "Requirement", requirement.id(), requirement.description(), source, spec.id());
  }

  private void projected(List<Element> elements, List<Provenance> sources, String namespace,
      String sourceId, String type, String name, String documentation, String document, String specId)
      throws IOException {
    if (blank(sourceId)) throw new IOException("Missing source id in " + document);
    String id = projectedId(namespace,sourceId);
    elements.add(new Element(id, type, name, documentation));
    sources.add(new Provenance(id, document, sourceId, specId));
  }

  static String projectionType(Component component) {
    String type=blank(component.archimateType())?component.type():component.archimateType();
    return !blank(type) && TYPES.contains(type) && !type.endsWith("Junction") ? type : null;
  }

  static String projectedId(String namespace,String sourceId) {
    return "legacy-" + UUID.nameUUIDFromBytes(
        (namespace.length() + ":" + namespace + ":" + sourceId).getBytes(StandardCharsets.UTF_8));
  }

  private static boolean blank(String s) { return s == null || s.isBlank(); }
}
