package dev.archcontext.service;

import static org.junit.jupiter.api.Assertions.*;

import dev.archcontext.util.Json;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class StrictContextTest {
  @TempDir Path tmp;
  final TaskContextService service = new TaskContextService();
  final Map<String, Object> args =
      new HashMap<>(
          Map.of(
              "task",
              "analysis",
              "budgetMode",
              "strict",
              "tokenBudget",
              1200,
              "requirementIds",
              List.of("credit")));
  final Path loyalty = Path.of("examples/loyalty");

  Map<String, Object> query(Path root, String op) throws Exception {
    var result = service.run(root, op, args);
    int actual = (Json.write(result).getBytes(StandardCharsets.UTF_8).length + 2) / 3;
    assertEquals(actual, result.get("estimatedTokens"));
    assertTrue(actual <= (int) args.get("tokenBudget"));
    assertEquals(false, result.get("budgetExceeded"));
    return result;
  }

  @Test
  void strictPagesAreCompleteAndStableAcrossBudgets() throws Exception {
    args.put("pageSize", 1);
    var ids = new LinkedHashSet<String>();
    int pages = 0;
    while (true) {
      var page = query(loyalty, "get_task_context");
      assertNull(page.get("status"));
      for (Object e : (List<?>) page.get("elements")) {
        String id = Json.MAPPER.valueToTree(e).get("id").asText();
        if (!id.equals("credit")) assertTrue(ids.add(id));
      }
      assertTrue(++pages < 30);
      if (!page.containsKey("nextOffset")) break;
      args.put("revision", page.get("revision"));
      args.put("offset", page.get("nextOffset"));
      args.put("tokenBudget", 1300);
    }
    assertEquals(Set.of("speed", "retention"), ids);
    assertTrue(pages >= 4);
    args.remove("revision");
    assertThrows(IllegalArgumentException.class, () -> query(loyalty, "get_task_context"));
  }

  @Test
  void everyResponseHonorsStrictBudget() throws Exception {
    args.put("tokenBudget", 128);
    for (String op :
        List.of("get_task_context", "explain_context", "assess_context", "analyze_impact"))
      query(loyalty, op);
    var first = query(loyalty, "get_task_context");
    assertEquals("insufficient_budget", first.get("status"));
    assertTrue((int) first.get("estimatedMinimumBudget") > 128);
    args.put("revision", first.get("revision"));
    args.put("elementId", "retention");
    assertEquals("insufficient_budget", query(loyalty, "expand_context").get("status"));
  }

  @Test
  void sharedRepoDoesNotLeakAnotherInitiativesRules() throws Exception {
    Path sample = Path.of("examples/sample-workspace/.archcontext");
    try (var paths = Files.walk(sample)) {
      for (Path path : paths.toList()) {
        Path dest = tmp.resolve(".archcontext").resolve(sample.relativize(path));
        if (Files.isDirectory(path)) Files.createDirectories(dest);
        else if (WorkspaceFormatService.isYaml(path)) Files.copy(path, dest);
      }
    }
    Path guideline = tmp.resolve(".archcontext/guidelines/extra.yaml");
    Files.writeString(
        guideline,
        """
        schemaVersion: "1.0"
        guideline:
          id: other
          title: Other
          relatedSpecs: [OTHER]
          appliesTo: {repositoryIds: [booking-api]}
          rules:
            - id: irrelevant
              statement:\
        """
            + " unrelated"
            + "x".repeat(30000)
            + "\n");
    args.putAll(
        Map.of(
            "requirementIds",
            List.of("FR-001"),
            "specId",
            "SPEC-001",
            "maxDepth",
            1,
            "includeEvidence",
            false,
            "includeChangeLog",
            "none",
            "includeGuidelines",
            "applicable"));
    var result = query(tmp, "get_task_context");
    assertNull(result.get("status"), result.toString());
    assertTrue(Json.write(result).contains("JAVA-BE-001"));
    assertFalse(Json.write(result).contains("irrelevant"));
    assertFalse(result.containsKey("sourceFiles"));
    Files.writeString(guideline, Files.readString(guideline).replace("[OTHER]", "[SPEC-001]"));
    args.put("revision", result.get("revision"));
    assertThrows(IllegalArgumentException.class, () -> query(tmp, "get_task_context"));
    args.remove("revision");
    assertEquals("insufficient_budget", query(tmp, "get_task_context").get("status"));
    args.put("architectureOnly", true);
    var graph = query(tmp, "get_task_context");
    assertFalse(graph.containsKey("governance"));
    assertTrue(graph.containsKey("elements"));
    assertEquals("incomplete", graph.get("coverage"));
  }
}
