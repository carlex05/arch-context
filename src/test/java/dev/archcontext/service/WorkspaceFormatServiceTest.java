package dev.archcontext.service;

import static org.junit.jupiter.api.Assertions.*;

import dev.archcontext.service.WorkspaceFormatService.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceFormatServiceTest {
  @TempDir Path root;
  private final WorkspaceFormatService service = new WorkspaceFormatService();

  private Path legacy() throws IOException {
    Path dir = root.resolve(".archcontext");
    Files.createDirectories(dir.resolve("specs"));
    Files.writeString(dir.resolve("solution.yaml"), """
        schemaVersion: "1.0"
        solution:
          id: demo
          name: Demo
        principles:
          - id: explicit
            title: Explicit decisions
        """);
    Files.writeString(dir.resolve("repositories.yaml"), "repositories: []\n");
    Files.writeString(dir.resolve("local.yaml"), "schemaVersion: '1.1'\nlocalRepositories: {}\n");
    Files.writeString(dir.resolve("specs/demo.yaml"), """
        schemaVersion: "1.1"
        spec:
          id: SPEC-1
          title: Loyalty points
          businessGoal: Retain customers
          functionalRequirements:
            - id: FR-1
              description: Credit points
          nonFunctionalRequirements:
            - id: NFR-1
              description: Process once
          constraints:
            - Existing contract
        """);
    Files.writeString(dir.resolve("custom.md"), "Preserve unknown data");
    return dir;
  }

  @Test void newWorkspaceStartsAtOneWithoutBackup() throws Exception {
    new WorkspaceService().init(root);
    assertEquals("1.0", service.detect(root));
    assertEquals("4", service.read(root).metamodelVersion());
    assertFalse(Files.exists(root.resolve(".archcontext/.migration-backups")));
  }

  @Test void migratesLegacyWithVersionCollisionPreservesBytesAndIsIdempotent() throws Exception {
    Path dir = legacy();
    Path spec = dir.resolve("specs/demo.yaml");
    byte[] original = Files.readAllBytes(spec);
    assertEquals("0.1", service.detect(root));
    service.migrateOnStartup(root);
    assertEquals("1.0", service.detect(root));
    assertEquals("4", service.read(root).metamodelVersion());
    try (var backups = Files.list(dir.resolve(WorkspaceFormatService.BACKUPS))) {
      Path backup = backups.findFirst().orElseThrow();
      assertTrue(Files.exists(backup.resolve("COMPLETE")));
      assertArrayEquals(original, Files.readAllBytes(backup.resolve("snapshot/specs/demo.yaml")));
      assertEquals("Preserve unknown data", Files.readString(backup.resolve("snapshot/custom.md")));
      assertTrue(Files.exists(backup.resolve("snapshot/local.yaml")));
    }
    assertArrayEquals(original, Files.readAllBytes(spec));
    byte[] manifest = Files.readAllBytes(dir.resolve(WorkspaceFormatService.MANIFEST));
    service.migrateOnStartup(root);
    assertArrayEquals(manifest, Files.readAllBytes(dir.resolve(WorkspaceFormatService.MANIFEST)));
    try (var backups = Files.list(dir.resolve(WorkspaceFormatService.BACKUPS))) {
      assertEquals(1, backups.count());
    }
  }

  @Test void invalidLegacyLeavesBackupButNoCommittedVersion() throws Exception {
    Path dir = legacy();
    Path spec = dir.resolve("specs/demo.yaml");
    Files.writeString(spec, "spec: [invalid\n");
    byte[] original = Files.readAllBytes(spec);
    assertThrows(IOException.class, () -> service.migrateOnStartup(root));
    assertEquals("0.1", service.detect(root));
    assertArrayEquals(original, Files.readAllBytes(spec));
    try (var backups = Files.list(dir.resolve(WorkspaceFormatService.BACKUPS))) {
      Path backup = backups.findFirst().orElseThrow();
      assertTrue(Files.exists(backup.resolve("COMPLETE")));
      assertArrayEquals(original, Files.readAllBytes(backup.resolve("snapshot/specs/demo.yaml")));
    }
    Files.writeString(spec, "spec:\n  id: SPEC-1\n  title: Fixed\n  businessGoal: Retention\n");
    service.migrateOnStartup(root);
    assertEquals("1.0", service.detect(root));
  }

  @Test void unknownFormatIsNeverDowngraded() throws Exception {
    Path dir = legacy();
    Path file = dir.resolve(WorkspaceFormatService.MANIFEST);
    Files.writeString(file, "formatVersion: '9.0'\nmetamodel: ArchiMate\nmetamodelVersion: '4'\n");
    byte[] original = Files.readAllBytes(file);
    assertThrows(IOException.class, () -> service.migrateOnStartup(root));
    assertArrayEquals(original, Files.readAllBytes(file));
    assertFalse(Files.exists(dir.resolve(WorkspaceFormatService.BACKUPS)));
  }

  @Test void projectionIsScopedAndReflectsChangesToSource() throws Exception {
    Path dir = legacy();
    service.migrateOnStartup(root);
    var context = new ArchitectureContextService().forSpec(root, "SPEC-1");
    assertEquals(List.of("Goal", "Requirement", "Requirement"),
        context.elements().stream().map(Element::type).toList());
    assertEquals(3, context.provenance().size());
    assertTrue(context.relationships().isEmpty());
    String originalId = context.elements().getFirst().id();
    Path spec = dir.resolve("specs/demo.yaml");
    Files.writeString(spec, Files.readString(spec).replace("Retain customers", "Improve retention"));
    var updated = new ArchitectureContextService().forSpec(root, "SPEC-1");
    assertEquals(originalId, updated.elements().getFirst().id());
    assertEquals("Improve retention", updated.elements().getFirst().documentation());
  }

  @Test void rejectsUnsupportedTypesAndDanglingRelationships() throws Exception {
    legacy();
    Manifest unsupported = new Manifest("1.0", "ArchiMate", "4", new Architecture(
        List.of(new Element("old", "Constraint", "Removed concept", null)), List.of()));
    assertThrows(IOException.class, () -> new ArchitectureContextService().validate(root, unsupported));
    Manifest dangling = new Manifest("1.0", "ArchiMate", "4", new Architecture(
        List.of(new Element("a", "Goal", "Goal", null)),
        List.of(new Relationship("r", "Association", "a", "missing"))));
    assertThrows(IOException.class, () -> new ArchitectureContextService().validate(root, dangling));
  }

  @Test void explicitAssociationIsIncludedInOneHopContext() throws Exception {
    Path dir = legacy();
    service.migrateOnStartup(root);
    var context = new ArchitectureContextService().forSpec(root, "SPEC-1");
    String goal = context.elements().getFirst().id();
    Manifest model = new Manifest("1.0", "ArchiMate", "4", new Architecture(
        List.of(new Element("cap", "Capability", "Loyalty management", "Capability")),
        List.of(new Relationship("association-1", "Association", "cap", goal))));
    WorkspaceFormatService.YAML.writeValue(dir.resolve(WorkspaceFormatService.MANIFEST).toFile(), model);
    var result = new ArchitectureContextService().forSpec(root, "SPEC-1");
    assertEquals(4, result.elements().size());
    assertEquals(1, result.relationships().size());
    assertEquals(2, new ArchitectureContextService().forElement(root, "cap").elements().size());
  }
}
