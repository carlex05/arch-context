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
  static final Set<String> TYPES = Set.of(
      "Stakeholder", "Driver", "Assessment", "Goal", "Outcome", "Principle", "Requirement",
      "Meaning", "Value", "Resource", "Capability", "ValueStream", "CourseOfAction",
      "Role", "Path", "Collaboration", "Process", "Function", "Service", "Event",
      "BusinessActor", "BusinessInterface", "BusinessObject", "Product",
      "ApplicationComponent", "ApplicationInterface", "DataObject",
      "Node", "Device", "SystemSoftware", "TechnologyInterface", "CommunicationNetwork",
      "Artifact", "Equipment", "Facility", "DistributionNetwork", "Material",
      "Deliverable", "WorkPackage", "Plateau", "Grouping", "Location");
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

  private Context select(Context all, Set<String> seeds) {
    Set<String> ids = new LinkedHashSet<>(seeds);
    List<Relationship> edges = all.relationships().stream()
        .filter(r -> seeds.contains(r.source()) || seeds.contains(r.target())).toList();
    for (Relationship edge : edges) {
      ids.add(edge.source());
      ids.add(edge.target());
    }
    return new Context(all.metamodelVersion(),
        all.elements().stream().filter(e -> ids.contains(e.id())).toList(), edges,
        all.provenance().stream().filter(p -> ids.contains(p.elementId())).toList());
  }

  Context model(Path root, Manifest manifest) throws IOException {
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
    Path specs = dir.resolve("specs");
    if (Files.isDirectory(specs)) {
      try (var stream = Files.list(specs)) {
        for (Path path : stream.filter(WorkspaceFormatService::isYaml).sorted().toList()) {
          Spec spec = yaml.read(path).spec;
          if (spec == null) continue;
          if (blank(spec.id())) throw new IOException("Missing spec id in " + path);
          String source = "specs/" + path.getFileName();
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
    Set<String> relationshipIds = new HashSet<>();
    for (Relationship relationship : relationships) {
      if (relationship == null || blank(relationship.id()) || !"Association".equals(relationship.type()))
        throw new IOException("Unsupported relationship in initial ArchiMate 4 profile: " + relationship);
      if (!relationshipIds.add(relationship.id()) || ids.contains(relationship.id()))
        throw new IOException("Duplicate architecture id: " + relationship.id());
      if (!ids.contains(relationship.source()) || !ids.contains(relationship.target()))
        throw new IOException("Dangling architecture relationship: " + relationship.id());
    }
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
    String id = "legacy-" + UUID.nameUUIDFromBytes(
        (namespace.length() + ":" + namespace + ":" + sourceId).getBytes(StandardCharsets.UTF_8));
    elements.add(new Element(id, type, name, documentation));
    sources.add(new Provenance(id, document, sourceId, specId));
  }

  private static boolean blank(String s) { return s == null || s.isBlank(); }
}
