package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;

import com.fasterxml.jackson.databind.node.*;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

/** Merge inline definitions by ID and validate the entire resolved graph before publication. */
public final class ArchitectureWriter {
  private static final List<String> FIELDS =
      List.of("elements", "relationships", "viewpoints", "views");

  public Map<String, Object> upsert(Path root, Map<String, Object> args) throws IOException {
    Path dir = root.resolve(WorkspaceService.DIR);
    Path file = dir.resolve(MANIFEST);
    if (Files.isSymbolicLink(dir) || !Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Expected a regular workspace manifest");
    try (var channel =
        FileChannel.open(
            dir.resolve(".migration.lock"),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE,
            LinkOption.NOFOLLOW_LINKS)) {
      var lock = channel.tryLock();
      if (lock == null) throw new IOException("Workspace is busy");
      try (lock) {
        return upsertLocked(root, args);
      }
    }
  }

  Map<String, Object> upsertLocked(Path root, Map<String, Object> args) throws IOException {
    boolean preview = !Boolean.FALSE.equals(args.get("dryRun"));
    Path dir = root.resolve(WorkspaceService.DIR);
    Path file = dir.resolve(MANIFEST);
    new WorkspaceFormatService().read(root);
    byte[] before = Files.readAllBytes(file);
    ObjectNode doc = (ObjectNode) YAML.readTree(before);
    ObjectNode graph = (ObjectNode) doc.path("architecture");
    var ids = new ArrayList<String>();
    boolean changed = false;
    for (String field : FIELDS) {
      if (!args.containsKey(field)) continue;
      var incoming = YAML.valueToTree(args.get(field));
      if (!incoming.isArray()) throw new IllegalArgumentException("Expected list: " + field);
      ArrayNode items = graph.withArray(field);
      Set<String> seen = new HashSet<>();
      for (var item : incoming) {
        String id = item.path("id").asText("");
        if (!item.path("id").isTextual() || id.isBlank() || !seen.add(id))
          throw new IllegalArgumentException("Missing or repeated ID in " + field);
        ids.add(id);
        int i = 0;
        while (i < items.size() && !id.equals(items.get(i).path("id").asText())) i++;
        if (i == items.size()) {
          items.add(item);
          changed = true;
        } else if (!items.get(i).equals(item)) {
          items.set(i, item);
          changed = true;
        }
      }
    }
    if (ids.isEmpty())
      throw new IllegalArgumentException("Supply at least one complete definition");
    byte[] bytes = YAML.writeValueAsBytes(doc);
    var candidate = YAML.readValue(bytes, Manifest.class);
    new ArchitectureContextService().validate(root, ArchitectureSources.resolve(dir, candidate));
    if (changed && !preview) {
      Path temp = Files.createTempFile(dir, ".architecture-", ".tmp");
      try {
        Files.write(temp, bytes);
        try (var out = FileChannel.open(temp, StandardOpenOption.WRITE)) {
          out.force(true);
        }
        if (!Arrays.equals(before, Files.readAllBytes(file)))
          throw new IOException("Manifest changed, retry");
        Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } finally {
        Files.deleteIfExists(temp);
      }
    }
    return Map.of(
        "dryRun", preview, "changed", changed, "ids", ids, "written", changed && !preview);
  }
}
