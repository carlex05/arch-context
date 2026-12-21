package dev.archcontext.service;

import static org.junit.jupiter.api.Assertions.*;

import dev.archcontext.util.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BetaFourContextTest {
  @TempDir Path root;
  final TaskContextService service = new TaskContextService();
  final Map<String, Object> args =
      new TreeMap<>(
          Map.of(
              "task",
              "analysis",
              "requirementIds",
              List.of("credit"),
              "budgetMode",
              "strict",
              "tokenBudget",
              1200));

  void sample(String name) throws Exception {
    var from = Path.of("examples", name, ".archcontext");
    try (var files = Files.walk(from)) {
      for (Path src : files.toList()) {
        Path dest = root.resolve(".archcontext").resolve(from.relativize(src));
        if (Files.isDirectory(src)) Files.createDirectories(dest);
        else if (WorkspaceFormatService.isYaml(src)) Files.copy(src, dest);
      }
    }
  }

  Map<String, Object> query() throws Exception {
    var out = service.run(root, "get_task_context", args);
    int bytes = Json.write(out).getBytes(StandardCharsets.UTF_8).length;
    assertEquals((bytes + 2) / 3, out.get("estimatedTokens"));
    assertTrue(bytes <= 3 * (int) args.get("tokenBudget"));
    return out;
  }

  @Test
  void exactBoundaryAndRetries() throws Exception {
    sample("loyalty");
    Path dir = Files.createDirectories(root.resolve(".archcontext/guidelines"));
    for (int budget : List.of(128, 999, 1000, 3497, 3506, 3507)) {
      args.put("tokenBudget", budget);
      var q = Json.MAPPER.convertValue(args, TaskContextService.Query.class);
      for (int delta = -4; delta <= 4; delta++) {
        Map<String, Object> out = new TreeMap<>(Map.of("revision", "test", "unicode", "á漢字🤖"));
        TaskContextService.measure(out, q);
        int target = budget * 3 + delta;
        out.put("padding", "");
        TaskContextService.measure(out, q);
        out.put("estimatedTokens", budget);
        int width = target - Json.write(out).getBytes(StandardCharsets.UTF_8).length;
        out.put("padding", "a".repeat(width));
        var answer = TaskContextService.finish(out, q);
        assertEquals(delta > 0, answer.containsKey("status"), budget + " / " + delta);
        assertTrue(Json.write(answer).getBytes(StandardCharsets.UTF_8).length <= 3 * budget);
      }
    }
    for (int length : List.of(1800, 2510, 9800, 9920, 10000, 10519)) {
      Files.writeString(
          dir.resolve("global.yaml"),
          "guideline:\n  id: global\n  title: Global\n  rules:\n    - id: R\n      statement: á漢字🤖"
              + "x".repeat(length)
              + "\n");
      args.put("tokenBudget", 128);
      var rejected = query();
      args.put("tokenBudget", rejected.get("estimatedMinimumBudget"));
      var page = query();
      assertNull(page.get("status"));
      assertTrue(Json.write(page).contains("á漢字🤖"));
      if (page.containsKey("nextItemMinimumBudget")) {
        args.put("tokenBudget", page.get("nextItemMinimumBudget"));
        var next = query();
        assertFalse(next.containsKey("nextItemMinimumBudget"));
        assertNull(next.get("status"));
      }
    }
  }

  @Test
  void scopeRevisionIgnoresDisconnectedNodeButSeesNewEdge() throws Exception {
    sample("loyalty");
    args.put("perspective", "business-to-technical");
    var result = query();
    assertTrue(Json.write(result).contains("Loyalty Service"));
    args.put("revision", result.get("revision"));
    Path file = root.resolve(".archcontext/architecture/application/extra.yaml");
    Files.writeString(file, "elements: [{id: iso, type: ApplicationComponent, name: Isolated}]\n");
    assertEquals(result.get("revision"), query().get("revision"));
    Files.writeString(
        file,
        "relationships: [{id: relates, type: Realization, source: iso, target: credit}]\n",
        StandardOpenOption.APPEND);
    assertThrows(IllegalArgumentException.class, this::query);
  }

  @Test
  void explicitRulesOverrideFamilyScope() throws Exception {
    sample("sample-workspace");
    Files.writeString(
        root.resolve(".archcontext/guidelines/scope.yaml"),
        """
guideline:
  id: scoped
  title: Scoped
  relatedSpecs: [OTHER]
  rules:
    - {id: legacy, statement: irrelevant}
    - {id: global, statement: preserve, applicability: {scope: global, repositoryTypes: [backend]}}
    - {id: local, statement: only-here, applicability: {scope: requirement, specificationIds: [SPEC-001], requirementIds: [FR-001]}}
    - {id: negative, statement: another-story, applicability: {scope: requirement, requirementIds: [FR-002]}}
    - {id: sql, statement: prepared, applicability: {scope: technology, technologies: [SQL]}}
""");
    args.putAll(
        Map.of(
            "specId",
            "SPEC-001",
            "requirementIds",
            List.of("FR-001"),
            "tokenBudget",
            8000,
            "technologies",
            List.of("SQL")));
    String result = Json.write(query());
    for (String included : List.of("preserve", "only-here", "prepared"))
      assertTrue(result.contains(included));
    for (String excluded : List.of("irrelevant", "another-story"))
      assertFalse(result.contains(excluded));
    args.put("explainSelection", true);
    assertTrue(Json.write(query()).contains("other-specification"));
  }

  @Test
  void optInProgressiveContextKeepsEveryConstraint() throws Exception {
    sample("sample-workspace");
    Path dir = root.resolve(".archcontext/guidelines");
    StringBuilder many =
        new StringBuilder("guideline:\n  id: additional\n  title: Additional\n  rules:\n");
    for (int i = 0; i < 30; i++)
      many.append("    - {id: R" + i + ", statement: " + "á".repeat(120) + "}\n");
    Files.writeString(dir.resolve("many.yaml"), many);
    args.putAll(
        Map.of("specId", "SPEC-001", "requirementIds", List.of("FR-001"), "detail", "overview"));
    assertEquals("insufficient_budget", query().get("status"));
    args.put("governanceMode", "paged");
    int count = 0, total = 0;
    var ids = new HashSet<String>();
    for (int i = 0; i < 50; i++) {
      var page = query();
      assertNull(page.get("status"));
      assertEquals("incomplete", page.get("coverage"));
      assertEquals("paged", page.get("governanceScope"));
      total = (int) page.get("governanceTotal");
      for (Object obj : (List<?>) page.get("governance")) {
        count++;
        var record = (Map<?, ?>) obj;
        if ("additional".equals(record.get("guideline")))
          assertTrue(ids.add(record.get("rule").toString()));
      }
      if (!page.containsKey("nextOffset")) break;
      args.put("offset", page.get("nextOffset"));
      args.put("revision", page.get("revision"));
      if (page.containsKey("nextItemMinimumBudget"))
        args.put("tokenBudget", page.get("nextItemMinimumBudget"));
    }
    assertEquals(30, ids.size());
    assertEquals(total, count);
  }
}
