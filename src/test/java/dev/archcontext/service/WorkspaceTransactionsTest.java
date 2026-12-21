package dev.archcontext.service;

import static org.junit.jupiter.api.Assertions.*;

import dev.archcontext.util.Json;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class WorkspaceTransactionsTest {
  @TempDir Path root;
  WorkspaceTransactions tx;
  final Map<String, Object> args = new LinkedHashMap<>();
  final List<Object> ops = new ArrayList<>();

  @BeforeEach
  void init() throws Exception {
    new WorkspaceService().init(root);
    tx = new WorkspaceTransactions(root);
    args.put("transactionId", "test-1");
    args.put("expectedRevision", revision());
    args.put("dryRun", false);
    args.put("operations", ops);
    ops.add(
        Map.of(
            "operation",
            "upsertRepository",
            "repository",
            Map.of("id", "payments", "name", "Payments", "type", "backend", "language", "java")));
    ops.add(
        Map.of(
            "operation",
            "upsertResponsibility",
            "repositoryId",
            "payments",
            "responsibility",
            Map.of("id", "refund", "description", "Refund")));
    ops.add(
        Map.of(
            "operation",
            "upsertComponent",
            "repositoryId",
            "payments",
            "component",
            Map.of(
                "id",
                "refund",
                "name",
                "Refund",
                "type",
                "service",
                "responsibilities",
                List.of("refund"))));
    ops.add(
        Map.of(
            "operation",
            "upsertSpec",
            "spec",
            Map.of(
                "id",
                "SPEC-01",
                "title",
                "Refunds",
                "owner",
                "Payments",
                "problem",
                "Manual payments",
                "businessGoal",
                "Automate refunds",
                "status",
                "draft",
                "affectedRepositories",
                List.of("payments"))));
    ops.add(
        Map.of(
            "operation",
            "upsertRequirement",
            "specId",
            "SPEC-01",
            "requirement",
            Map.of("id", "FR-1", "description", "Support refunds")));
    ops.add(
        Map.of(
            "operation",
            "upsertElement",
            "element",
            Map.of("id", "goal", "type", "Goal", "name", "Refund")));
  }

  String revision() {
    return tx.locked(tx::revisionLocked);
  }

  @Test
  void previewCommitRetryAndConflict() throws Exception {
    args.remove("dryRun");
    var preview = tx.apply(args);
    assertEquals("VALID", preview.get("status"));
    assertEquals(args.get("expectedRevision"), revision());
    args.put("dryRun", false);
    args.put("proposalHash", "wrong");
    assertThrows(IllegalArgumentException.class, () -> tx.apply(args));
    args.put("proposalHash", preview.get("proposalHash"));
    var result = tx.apply(args);
    assertEquals("COMMITTED", result.get("status"));
    assertEquals(result.get("workspaceRevision"), revision());
    assertNotEquals(args.get("expectedRevision"), revision());
    assertEquals(
        Json.MAPPER.valueToTree(result),
        Json.MAPPER.valueToTree(new WorkspaceTransactions(root).apply(args)));
    assertFalse(new SearchService(root).search("refund", List.of(), 20).isEmpty());
    args.put("transactionId", "second");
    assertTrue(
        assertThrows(IllegalArgumentException.class, () -> tx.apply(args))
            .getMessage()
            .contains("REVISION_CONFLICT"));
    args.put("transactionId", "test-1");
    ops.removeLast();
    assertThrows(IllegalArgumentException.class, () -> tx.apply(args));
  }

  @Test
  void failureInLastDefinitionNeverPublishes() {
    ops.add(
        Map.of(
            "operation",
            "upsertRelationship",
            "relationship",
            Map.of("id", "invalid", "type", "Realization", "source", "missing", "target", "goal")));
    assertThrows(IllegalArgumentException.class, () -> tx.apply(args));
    assertEquals(args.get("expectedRevision"), revision());
  }

  static final class Crash extends Error {}

  void crash(String at, int occurrence) {
    int[] count = {0};
    var faulty =
        new WorkspaceTransactions(
            root,
            event -> {
              if (event.equals(at) && ++count[0] == occurrence) throw new Crash();
            });
    assertThrows(Crash.class, () -> faulty.apply(args));
  }

  @Test
  void recoveryBeforeCommitRestoresOldFilesAndRemovesNewOnes() throws Exception {
    crash("published", 2);
    assertTrue(Files.exists(root.resolve(".archcontext/specs/SPEC-01.yaml")));
    new WorkspaceFormatService().migrateOnStartup(root);
    assertEquals(args.get("expectedRevision"), revision());
    assertFalse(Files.exists(root.resolve(".archcontext/specs/SPEC-01.yaml")));
    assertEquals("COMMITTED", tx.apply(args).get("status"));
  }

  @Test
  void recoveryAfterCommitRebuildsIndexAndReplaysReceipt() throws Exception {
    crash("committed", 1);
    new WorkspaceFormatService().migrateOnStartup(root);
    assertEquals(revision(), tx.apply(args).get("workspaceRevision"));
    assertFalse(new SearchService(root).search("refund", List.of(), 20).isEmpty());
  }

  @Test
  void competingSessionCannotReadOrWriteDuringPublication() {
    var other = new WorkspaceTransactions(root);
    tx.locked(
        () -> {
          assertThrows(IllegalArgumentException.class, () -> other.apply(args));
          assertThrows(IllegalArgumentException.class, () -> other.locked(other::revisionLocked));
          return null;
        });
  }

  @Test
  void invalidOperationsFailClosed() {
    for (var bad :
        List.of(
            Map.of("operation", "upsertSpec", "spec", Map.of("id", "../outside")),
            Map.of("operation", "deleteWorkspace"),
            ops.getFirst())) {
      ops.add(bad);
      assertThrows(IllegalArgumentException.class, () -> tx.apply(args));
      ops.removeLast();
      assertEquals(args.get("expectedRevision"), revision());
    }
  }

  @Test
  void updateModularSourceWithoutDuplicatingInlineDeclarations() throws Exception {
    Path sample = Path.of("examples/loyalty/.archcontext");
    try (var paths = Files.walk(sample)) {
      for (Path path : paths.toList()) {
        Path dest = root.resolve(".archcontext").resolve(sample.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(dest);
        else if (WorkspaceFormatService.isYaml(path))
          Files.copy(path, dest, StandardCopyOption.REPLACE_EXISTING);
      }
    }
    args.put("expectedRevision", revision());
    ops.clear();
    ops.add(
        Map.of(
            "operation",
            "upsertElement",
            "element",
            Map.of("id", "retention", "type", "Goal", "name", "Retain members")));
    ops.add(
        Map.of(
            "operation",
            "upsertView",
            "view",
            Map.of(
                "id",
                "loyalty",
                "viewpoint",
                "trace",
                "name",
                "Latest",
                "elements",
                List.of("credit", "speed"),
                "relationships",
                List.of("enables"))));
    var result = tx.apply(args);
    assertEquals(
        List.of("architecture/business/goals.yaml"),
        ((WorkspaceState.ChangeSet) result.get("changes")).files());
    assertEquals(2, new ArchitectureContextService().forView(root, "loyalty").elements().size());
  }

  @Test
  void noPublicationOnExternalChangeBeforeCommit() throws Exception {
    var file = root.resolve(".archcontext/repositories.yaml");
    Files.writeString(file, "# external edit\n", StandardOpenOption.APPEND);
    assertTrue(
        assertThrows(IllegalArgumentException.class, () -> tx.apply(args))
            .getMessage()
            .contains("REVISION_CONFLICT"));
    assertTrue(Files.readString(file).endsWith("# external edit\n"));
  }

  @Test
  void repeatedRecoveryAndOrdinaryFailure() throws Exception {
    crash("prepared", 1);
    assertEquals(args.get("expectedRevision"), revision());
    var broken =
        new WorkspaceTransactions(
            root,
            event -> {
              if (event.equals("published")) throw new IllegalStateException("I/O fixture");
            });
    assertThrows(IllegalStateException.class, () -> broken.apply(args));
    assertEquals(args.get("expectedRevision"), revision());
    assertFalse(Files.exists(root.resolve(".archcontext/.transactions/pending.json")));
  }

  @Test
  void competingCommitDuringValidationWinsWithoutLostUpdates() {
    var otherArgs = new LinkedHashMap<>(args);
    otherArgs.put("transactionId", "other");
    otherArgs.put("operations", List.of(ops.getFirst()));
    var first =
        new WorkspaceTransactions(
            root,
            event -> {
              if (event.equals("validated")) {
                assertEquals(args.get("expectedRevision"), revision());
                assertEquals("COMMITTED", tx.apply(otherArgs).get("status"));
              }
            });
    assertTrue(
        assertThrows(IllegalArgumentException.class, () -> first.apply(args))
            .getMessage()
            .contains("REVISION_CONFLICT"));
    assertFalse(Files.exists(root.resolve(".archcontext/specs/SPEC-01.yaml")));
    assertEquals(tx.apply(otherArgs).get("workspaceRevision"), revision());
  }
}
