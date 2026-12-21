package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;
import static java.nio.charset.StandardCharsets.UTF_8;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import dev.archcontext.domain.Models.*;
import dev.archcontext.util.Json;
import java.io.IOException;
import java.security.*;
import java.util.*;

/** Immutable source snapshot. Mutable trees exist only within one invocation of apply. */
record WorkspaceState(SortedMap<String, String> files) {
  WorkspaceState {
    files = Collections.unmodifiableSortedMap(new TreeMap<>(files));
  }

  static Object canonical(Object o) {
    if (o instanceof List<?> l) return l.stream().map(WorkspaceState::canonical).toList();
    if (o instanceof Map<?, ?> m) {
      var sorted = new TreeMap<String, Object>();
      m.forEach((k, v) -> sorted.put(k.toString(), canonical(v)));
      return sorted;
    }
    return o;
  }

  static String hash(Object value) {
    try {
      return HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(Json.write(value).getBytes(UTF_8)));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException(e);
    }
  }

  String revision() {
    return hash(files);
  }

  record ChangeSet(String baseRevision, String candidateRevision, List<String> files) {}

  ChangeSet diff(WorkspaceState next) {
    return new ChangeSet(
        revision(),
        next.revision(),
        next.files.keySet().stream()
            .filter(k -> !Objects.equals(files.get(k), next.files.get(k)))
            .toList());
  }

  enum Kind {
    upsertRepository(RepositoryDefinition.class, "repositories"),
    upsertComponent(Component.class, "components"),
    upsertResponsibility(Responsibility.class, "responsibilities"),
    upsertSpec(Spec.class, "spec"),
    upsertRequirement(Requirement.class, "functionalRequirements"),
    upsertElement(Element.class, "elements"),
    upsertRelationship(Relationship.class, "relationships"),
    upsertViewpoint(Viewpoint.class, "viewpoints"),
    upsertView(View.class, "views");

    final Class<?> type;
    final String field;

    Kind(Class<?> type, String field) {
      this.type = type;
      this.field = field;
    }

    String key() {
      String suffix = name().substring(6);
      return Character.toLowerCase(suffix.charAt(0)) + suffix.substring(1);
    }

    String parent() {
      return switch (this) {
        case upsertComponent, upsertResponsibility -> "repositoryId";
        case upsertRequirement -> "specId";
        default -> null;
      };
    }
  }

  private static String id(JsonNode node, String key) {
    String value = node.path(key).textValue();
    if (value == null || value.isBlank()) throw new IllegalArgumentException("Expected " + key);
    return value;
  }

  private static int find(ArrayNode list, String key) {
    int index = -1;
    for (int i = 0; i < list.size(); i++)
      if (key.equals(list.get(i).path("id").textValue())) {
        if (index >= 0) throw new IllegalArgumentException("Ambiguous id: " + key);
        index = i;
      }
    return index;
  }

  private static ObjectNode document(Map<String, ObjectNode> docs, String file) {
    return docs.computeIfAbsent(file, k -> YAML.createObjectNode().put("schemaVersion", "1.0"));
  }

  WorkspaceState apply(List<?> operations, Map<String, String> origins) throws IOException {
    var docs = new TreeMap<String, ObjectNode>();
    var specs = new HashMap<String, String>();
    var sources = new HashSet<>(origins.values());
    for (var entry : files.entrySet()) {
      String path = entry.getKey();
      if (!(path.equals(MANIFEST)
          || path.equals("repositories.yaml")
          || path.startsWith("specs/")
          || sources.contains(path))) continue;
      if (!(YAML.readTree(entry.getValue()) instanceof ObjectNode doc))
        throw new IllegalArgumentException("Invalid document: " + path);
      docs.put(path, doc);
      if (path.startsWith("specs/")
          && doc.has("spec")
          && specs.put(id(doc.get("spec"), "id"), path) != null)
        throw new IllegalArgumentException("Duplicate spec ID");
    }
    var changed = new TreeSet<String>();
    var seen = new HashSet<List<String>>();
    for (Object raw : operations) {
      JsonNode op = Json.MAPPER.valueToTree(raw);
      Kind kind = Kind.valueOf(id(op, "operation"));
      String parent = kind.parent() == null ? "" : id(op, kind.parent());
      if (op.size() != (kind.parent() == null ? 2 : 3)
          || !(op.get(kind.key()) instanceof ObjectNode value))
        throw new IllegalArgumentException(
            "Expected " + kind.key() + " and only declared operation fields");
      String key = id(value, "id");
      if (!seen.add(List.of(kind.name(), parent, key)))
        throw new IllegalArgumentException("Repeated operation: " + key);
      if (kind == Kind.upsertRepository || kind == Kind.upsertSpec) {
        for (var previous : seen) {
          var child = Kind.valueOf(previous.getFirst());
          if (key.equals(previous.get(1))
              && (kind == Kind.upsertRepository ? "repositoryId" : "specId").equals(child.parent()))
            throw new IllegalArgumentException(
                "Apply the parent definition before child edits: " + key);
        }
      }
      Json.MAPPER.treeToValue(value, kind.type);
      String file;
      ObjectNode target;
      switch (kind) {
        case upsertRepository, upsertComponent, upsertResponsibility -> {
          file = "repositories.yaml";
          target = document(docs, file);
          if (!parent.isEmpty()) {
            var repos = target.withArray("repositories");
            int index = find(repos, parent);
            if (index < 0) throw new IllegalArgumentException("Unknown repository: " + parent);
            target = (ObjectNode) repos.get(index);
          }
        }
        case upsertSpec, upsertRequirement -> {
          if (kind == Kind.upsertSpec) {
            file = specs.get(key);
            if (file == null) {
              if (!key.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}"))
                throw new IllegalArgumentException("Unsafe spec ID");
              file = "specs/" + key + ".yaml";
              for (String name : docs.keySet())
                if (name.equalsIgnoreCase(file))
                  throw new IllegalArgumentException("Spec filename collision");
              specs.put(key, file);
            }
            var doc = document(docs, file);
            if (!value.equals(doc.get("spec"))) {
              doc.set("spec", value);
              changed.add(file);
            }
            continue;
          }
          file = specs.get(parent);
          if (file == null) throw new IllegalArgumentException("Unknown spec: " + parent);
          if (value.path("description").asText("").isBlank())
            throw new IllegalArgumentException("Missing requirement description");
          target = (ObjectNode) docs.get(file).get("spec");
        }
        default -> {
          file = origins.getOrDefault(key, MANIFEST);
          target = docs.get(file);
          if (file.equals(MANIFEST)) target = (ObjectNode) target.get("architecture");
        }
      }
      var array = target.withArray(kind.field);
      int index = find(array, key);
      if (index >= 0 && value.equals(array.get(index))) continue;
      if (index < 0) array.add(value);
      else array.set(index, value);
      changed.add(file);
    }
    var next = new TreeMap<>(files);
    for (String file : changed) next.put(file, YAML.writeValueAsString(docs.get(file)));
    return new WorkspaceState(next);
  }
}
