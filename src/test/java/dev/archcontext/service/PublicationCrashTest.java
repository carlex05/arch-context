package dev.archcontext.service;

import static org.junit.jupiter.api.Assertions.*;

import dev.archcontext.util.Json;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Child process barriers only exist in the test classpath. */
class PublicationCrashTest {
  @TempDir Path temp;

  public static void main(String[] args) throws Exception {
    Path root = Path.of(args[0]);
    var request = Json.MAPPER.readValue(root.resolve("request.json").toFile(), Map.class);
    int[] n = {0};
    new WorkspaceTransactions(
            root,
            phase -> {
              if (phase.equals(args[1]) && ++n[0] == Integer.parseInt(args[2])) {
                System.out.println("REACHED");
                System.out.flush();
                try {
                  System.in.read();
                } catch (Exception e) {
                  throw new RuntimeException(e);
                }
              }
            })
        .apply(request);
    throw new AssertionError("Missed phase");
  }

  @Test
  void killAtDurableBoundaries() throws Exception {
    for (String point :
        List.of("prepared:1", "published:1", "published:3", "committed:1", "indexed:1")) {
      Path root = Files.createDirectory(temp.resolve(point.replace(':', '-')));
      var fixture = new WorkspaceTransactionsTest();
      fixture.root = root;
      fixture.init();
      new ImportService().importWorkspace(root);
      Files.writeString(root.resolve("request.json"), Json.write(fixture.args));
      Path marker = root.resolve("marker.txt");
      var process =
          new ProcessBuilder(
                  Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                  "-cp",
                  System.getProperty(
                      "surefire.test.class.path", System.getProperty("java.class.path")),
                  PublicationCrashTest.class.getName(),
                  root.toString(),
                  point.split(":")[0],
                  point.split(":")[1])
              .redirectOutput(marker.toFile())
              .redirectError(ProcessBuilder.Redirect.INHERIT)
              .start();
      try {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20);
        while (process.isAlive() && Files.size(marker) == 0 && System.nanoTime() < deadline)
          Thread.sleep(15);
        assertEquals("REACHED", Files.readString(marker).trim(), point);
        assertTrue(process.isAlive());
      } finally {
        process.destroyForcibly();
        assertTrue(process.waitFor(10, TimeUnit.SECONDS));
      }
      new WorkspaceFormatService().migrateOnStartup(root);
      boolean committed = point.startsWith("committed") || point.startsWith("indexed");
      assertEquals(
          !committed, fixture.revision().equals(fixture.args.get("expectedRevision")), point);
      assertEquals(committed, Files.exists(root.resolve(".archcontext/specs/SPEC-01.yaml")));
      assertEquals(committed, !new SearchService(root).search("refund", List.of(), 20).isEmpty());
      assertEquals(committed, !new RepositoryService().list(root).isEmpty());
      assertEquals(
          committed, !new WorkspaceFormatService().read(root).architecture().elements().isEmpty());
      assertFalse(Files.exists(root.resolve(".archcontext/.transactions/pending.json")));
      var receipt = fixture.tx.apply(fixture.args);
      assertEquals(fixture.revision(), receipt.get("workspaceRevision"));
      assertEquals(
          receipt.get("workspaceRevision"),
          fixture.tx.apply(fixture.args).get("workspaceRevision"));
      var next =
          Map.<String, Object>of(
              "transactionId",
              "followup",
              "expectedRevision",
              fixture.revision(),
              "dryRun",
              false,
              "operations",
              List.of(
                  Map.of(
                      "operation",
                      "upsertRequirement",
                      "specId",
                      "SPEC-01",
                      "requirement",
                      Map.of("id", "FR-1", "description", "UniqueReindexedText"))));
      assertEquals("COMMITTED", fixture.tx.apply(next).get("status"));
      assertFalse(new SearchService(root).search("UniqueReindexedText", List.of(), 20).isEmpty());
      assertTrue(new SearchService(root).search("Support refunds", List.of(), 20).isEmpty());
      assertTrue(fixture.tx.metrics().containsKey("incrementalIndexCount"));
    }
  }
}
