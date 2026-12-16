package dev.archcontext.service;

import static org.junit.jupiter.api.Assertions.*;
import dev.archcontext.util.Json;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TaskContextServiceTest {
  @TempDir Path temp;
  final TaskContextService service=new TaskContextService();
  final Path loyalty=Path.of("examples/loyalty");
  final Path booking=Path.of("examples/sample-workspace");
  final String get="get_task_context";
  Map<String,Object> request() {
    var args=new LinkedHashMap<String,Object>();
    args.put("requirementIds",List.of("credit"));
    args.put("task","implementation");
    return args;
  }

  @Test void pathsHaveSourcesAndAnalysisSkipsImplementation() throws Exception {
    var args=request();
    var initial=service.run(loyalty,get,args);
    assertEquals(4,initial.get("selectedCount"));
    assertTrue(Json.write(initial).contains("architecture/business/goals.yaml"));
    assertEquals(Json.write(initial),Json.write(service.run(loyalty,get,args)));
    args.put("task","analysis");
    var analysis=service.run(loyalty,get,args);
    assertEquals(3,analysis.get("selectedCount"));
    assertFalse(Json.write(analysis).contains("Loyalty Service"));
    args.put("elementId","retention");
    var why=service.run(loyalty,"explain_context",args);
    assertEquals(Map.of("retention",List.of("credit","enables","speed","contributes","retention")),
        why.get("explicitPaths"));
  }

  @Test void viewAndDirectionalFiltersNeverFallBackToWholeGraph() throws Exception {
    var args=request();
    args.put("concerns",List.of("Customer retention"));
    args.put("stakeholders",List.of("Architect"));
    args.put("traversal",Map.of("Realization",Map.of("direction","incoming","maxDepth",1)));
    var result=service.run(loyalty,get,args);
    assertEquals(List.of("trace"),result.get("viewpoints"));
    assertEquals(2,result.get("selectedCount"));
    assertTrue(Json.write(result).contains("Loyalty Service"));
    args.put("stakeholders",List.of("Unknown"));
    assertThrows(IllegalArgumentException.class,()->service.run(loyalty,get,args));
  }

  @Test void domainAndAspectKeepSeeds() throws Exception {
    var args=request();
    args.put("domains",List.of("APPLICATION"));
    args.put("aspects",List.of("ACTIVE"));
    assertEquals(2,service.run(loyalty,get,args).get("selectedCount"));
    args.put("domains",List.of("OTHER"));
    assertThrows(IllegalArgumentException.class,()->service.run(loyalty,get,args));
  }

  @Test void expansionRequiresSameScopeAndRevision() throws Exception {
    var args=request();
    args.put("detail","overview");
    var first=service.run(loyalty,get,args);
    assertFalse(Json.write(first).contains("publicApi"));
    args.put("revision",first.get("revision"));
    args.put("elementId","app");
    var expanded=service.run(loyalty,"expand_context",args);
    assertTrue(Json.write(expanded).contains("publicApi"));
    assertEquals(2,((List<?>)expanded.get("elements")).size());
    args.put("maxDepth",1);
    assertThrows(IllegalArgumentException.class,()->service.run(loyalty,"expand_context",args));
    args.remove("maxDepth");
    args.put("elementId","unrelated");
    assertThrows(IllegalArgumentException.class,()->service.run(loyalty,"expand_context",args));
  }

  @Test void assessmentAndImpactSeparateEvidenceFromCausation() throws Exception {
    var args=request();
    var assessment=service.run(loyalty,"assess_context",args);
    assertFalse(assessment.containsKey("elements"));
    assertTrue(Json.write(assessment).contains("acceptance:credit"));
    var impact=service.run(loyalty,"analyze_impact",Map.of("requirementIds",List.of("credit")));
    assertEquals("checks-passed",impact.get("coverage"));
    assertTrue(Json.write(impact).contains("demo:illustrative-cohort"));
    assertTrue(impact.containsKey("attribution"));
  }

  @Test void smallBudgetRetainsRulesAndDoesNotInventRealization() throws Exception {
    var args=request();
    args.put("requirementIds",List.of("FR-001","FR-002"));
    args.put("specId","SPEC-001");
    args.put("repositoryId","booking-api");
    args.put("tokenBudget",128);
    var result=service.run(booking,get,args);
    assertEquals(true,result.get("budgetExceeded"));
    assertEquals(2,result.get("selectedCount"));
    assertEquals(List.of(),result.get("relationships"));
    for (String expected : List.of("ADR-001","JAVA-BE-001","NFR-001","must not directly access","realization:"))
      assertTrue(Json.write(result).contains(expected),expected);
    args.put("repositoryId","traveler-web");
    var front=service.run(booking,get,args);
    assertFalse(Json.write(front).contains("JAVA-BE-001"));
    args.put("repositoryId","not-a-repo");
    assertThrows(IllegalArgumentException.class,()->service.run(booking,get,args));
  }

  @Test void plateauExcludesTargetAndExpansionDetectsFileChanges() throws Exception {
    Path file=Files.createDirectory(temp.resolve(".archcontext")).resolve("workspace.yaml");
    String model="""
        formatVersion: "1.0"
        metamodel: ArchiMate
        metamodelVersion: "4"
        architecture:
          elements:
            - {id: credit, type: Requirement, name: Credit}
            - {id: old, type: ApplicationComponent, name: Monolith}
            - {id: future, type: ApplicationComponent, name: Microservice}
            - {id: now, type: Plateau, name: Current}
          relationships:
            - {id: cur, type: Aggregation, source: now, target: credit}
            - {id: cur2, type: Aggregation, source: now, target: old}
            - {id: first, type: Realization, source: old, target: credit}
            - {id: second, type: Realization, source: future, target: credit}
        """;
    Files.writeString(file,model);
    var args=request();
    args.put("plateauId","now");
    var result=service.run(temp,get,args);
    assertEquals(2,result.get("selectedCount"));
    assertFalse(Json.write(result).contains("Microservice"));
    args.put("revision",result.get("revision"));
    args.put("elementId","old");
    Files.writeString(file,model.replace("Monolith","Legacy"));
    assertThrows(IllegalArgumentException.class,()->service.run(temp,"expand_context",args));
  }

  @Test void budgetsAndDerivedEvidenceReferOnlyToIncludedFacts() throws Exception {
    var args=request();
    args.put("includeDerived",true);
    var full=service.run(loyalty,get,args);
    assertFalse(((List<?>)full.get("derived")).isEmpty());
    args.put("tokenBudget",220);
    var small=service.run(loyalty,get,args);
    assertTrue((int)small.get("omittedCount")>0);
    assertTrue(((List<?>)small.get("derived")).isEmpty());
    assertEquals((Json.write(small).getBytes(java.nio.charset.StandardCharsets.UTF_8).length+2)/3,
        small.get("estimatedTokens"));
    args.put("maxDepth",99);
    assertThrows(IllegalArgumentException.class,()->service.run(loyalty,get,args));
  }

  @Test void linkedAndObsoleteDecisionsAndTermSelection() throws Exception {
    Path base=Files.createDirectories(temp.resolve(".archcontext"));
    Files.createDirectories(base.resolve("adrs"));
    Files.createDirectories(base.resolve("specs"));
    Files.writeString(base.resolve("workspace.yaml"),"""
        formatVersion: "1.0"
        metamodel: ArchiMate
        metamodelVersion: "4"
        architecture: {elements: [], relationships: []}
        """);
    Files.writeString(base.resolve("solution.yaml"),"""
        solution:
          id: banking
          glossary:
            - {term: Account, definition: Ledger account}
            - {term: BIC, definition: Other term}
        """);
    Files.writeString(base.resolve("adrs/old.yaml"),"""
        adr: {id: obsolete, status: superseded, supersededBy: current, decision: Stale rule}
        """);
    Files.writeString(base.resolve("adrs/current.yaml"),"""
        adr: {id: current, status: accepted, decision: Current rule, context: Decision rationale}
        """);
    Files.writeString(base.resolve("specs/spec.yaml"),"""
        spec:
          id: S
          status: active
          functionalRequirements:
            - {id: credit, description: Credit an account}
          relatedAdrs: [obsolete, missing, current]
        """);
    var args=request();
    args.put("specId","S");
    var result=Json.write(service.run(temp,get,args));
    assertTrue(result.contains("Ledger account"));
    assertTrue(result.contains("verify-adr:obsolete"));
    assertTrue(result.contains("missing-adr:missing"));
    assertTrue(result.contains("Current rule"));
    assertFalse(result.contains("Stale rule"));
    assertFalse(result.contains("Other term"));
    assertFalse(result.contains("Decision rationale"));
    args.put("detail","evidence");
    assertTrue(Json.write(service.run(temp,get,args)).contains("Decision rationale"));
  }

  @Test void sharedOutcomeDoesNotPullSiblingRequirementsIntoImplementation() throws Exception {
    Path file=Files.createDirectory(temp.resolve(".archcontext")).resolve("workspace.yaml");
    Files.writeString(file,"""
        formatVersion: "1.0"
        metamodel: ArchiMate
        metamodelVersion: "4"
        architecture:
          elements:
            - {id: credit, type: Requirement, name: Credit}
            - {id: refund, type: Requirement, name: Refund}
            - {id: common, type: Outcome, name: Shared}
          relationships:
            - {id: first, type: Realization, source: credit, target: common}
            - {id: second, type: Realization, source: refund, target: common}
        """);
    var args=request();
    assertEquals(2,service.run(temp,get,args).get("selectedCount"));
    assertEquals(3,service.run(temp,"analyze_impact",args).get("selectedCount"));
    args.put("requirementIds",List.of("credit","refund"));
    assertEquals(3,service.run(temp,get,args).get("selectedCount"));
  }
}
