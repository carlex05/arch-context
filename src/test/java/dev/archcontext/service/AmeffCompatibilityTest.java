package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AmeffCompatibilityTest {
  @TempDir Path temp;
  private final ArchitectureExchange adapter = new ArchitectureExchange();
  private static final String CONFIG = "target: AMEFF-3.1\nmappings: {read: ApplicationFunction}";

  private void workspace(String body) throws Exception {
    Files.writeString(
        Files.createDirectories(temp.resolve(".archcontext")).resolve("workspace.yaml"),
        "formatVersion: '1.0'\nmetamodel: ArchiMate\nmetamodelVersion: '4'\narchitecture:\n"
            + body.indent(2));
  }

  @Test
  void accessAndRealizationProjectAndRoundTripWithoutChangingNativeGraph() throws Exception {
    workspace(
        """
elements:
  - {id: read, type: Function, name: Read}
  - {id: data, type: DataObject, name: Orders}
  - {id: query, type: Service, name: Query}
relationships:
  - {id: provides, source: read, type: Realization, target: query}
  - {id: reads, source: read, type: Access, target: data, targetMultiplicity: "0..*"}
viewpoints:
  - {id: flow, name: Flow, elementTypes: [Function, DataObject, Service], relationshipTypes: [Access], stakeholders: [IT], concerns: [Cost]}
views:
  - id: view
    viewpoint: flow
    elements: [read, data]
    relationships: [reads]
    layout: {read: {x: 1, y: 1, width: 120, height: 45}, data: {x: 300, y: 1, width: 120, height: 45}}
""");
    var nativeGraph = ArchitectureExchange.load(temp);
    assertThrows(IOException.class, () -> ArchitectureExchange.xml(nativeGraph));
    var result = adapter.translate(temp, null, null);
    assertTrue(result.report().ready());
    assertTrue(result.xml().contains("xsi:type=\"ApplicationFunction\""));
    assertTrue(result.xml().contains("xsi:type=\"ApplicationService\""));
    assertTrue(result.xml().contains("allowedElementType type=\"TechnologyFunction\""));
    assertEquals(nativeGraph, adapter.review(result.xml(), null).architecture());
    assertThrows(
        IOException.class,
        () ->
            adapter.review(
                result.xml().replace("<allowedElementType type=\"ApplicationFunction\"/>", ""),
                null));
    assertEquals(nativeGraph, ArchitectureExchange.load(temp));
    assertThrows(
        IOException.class,
        () ->
            adapter.review(
                result.xml().replace("identifier=\"reads\"", "identifier=\"other\""), null));
  }

  @Test
  void reportAllMissingAndConflictingLayersWithoutGuessingFromNames() throws Exception {
    workspace(
        """
        elements:
          - {id: read, type: Function, name: ApplicationFunction}
          - {id: data, type: DataObject, name: Orders}
          - {id: file, type: Artifact, name: Snapshot}
          - {id: notify, type: Event, name: BusinessEvent}
        relationships:
          - {id: first, source: read, type: Access, target: data}
          - {id: second, source: read, type: Access, target: file}
        """);
    var result = adapter.translate(temp, null, null);
    assertNull(result.xml());
    assertEquals(2, result.report().errors().size());
    assertEquals(
        Set.of("Technology", "Application"), result.report().decisions().getFirst().evidence());
    assertEquals(1, adapter.translate(temp, CONFIG, null).report().errors().size());
    assertTrue(
        adapter
            .translate(temp, CONFIG.replace("}", ", notify: BusinessEvent}"), null)
            .report()
            .ready());
  }

  @Test
  void invalidOverridesAndMissingSchemasCannotAuthorizeOutput() throws Exception {
    workspace(
        """
        elements:
          - {id: read, type: Function, name: Read}
        relationships: []
        """);
    assertFalse(
        adapter.translate(temp, CONFIG.replace("Function", "Process"), null).report().ready());
    assertFalse(adapter.translate(temp, CONFIG.replace("read", "typo"), null).report().ready());
    assertThrows(
        IOException.class, () -> adapter.translate(temp, CONFIG.replace("3.1", "4"), null));
    assertThrows(Exception.class, () -> adapter.translate(temp, CONFIG, temp));
    assertEquals(
        "Function",
        adapter
            .review(adapter.translate(temp, CONFIG, null).xml(), null)
            .architecture()
            .elements()
            .getFirst()
            .type());
  }

  @Test
  void preservesProfilesAndImpactsAndReflectsExternalEdits() throws Exception {
    var example = Path.of("examples/loyalty");
    var before = ArchitectureExchange.load(example);
    var xml = adapter.translate(example, null, null).xml();
    var after =
        adapter.review(xml.replace(">Loyalty Service<", ">New service<"), null).architecture();
    assertEquals(before.profiles(), after.profiles());
    assertEquals(before.impacts(), after.impacts());
    assertEquals(before.relationships(), after.relationships());
    assertEquals(
        before.elements().stream()
            .filter(e -> e.id().equals("app"))
            .findFirst()
            .orElseThrow()
            .attributes(),
        after.elements().stream()
            .filter(e -> e.name().equals("New service"))
            .findFirst()
            .orElseThrow()
            .attributes());
    assertThrows(
        IOException.class, () -> adapter.review(xml.replace(AmeffMetadata.NAME, "other"), null));
  }

  @Test
  void followsAssignmentThroughRolesAndPreservesCustomViewpoint() throws Exception {
    workspace(
        """
elements:
  - {id: actor, type: BusinessActor, name: Author}
  - {id: role, type: Role, name: Reviewer}
  - {id: read, type: Function, name: Read}
relationships:
  - {id: performs, type: Assignment, source: role, target: read}
  - {id: fills, type: Assignment, source: actor, target: role}
viewpoints:
  - {id: review, name: Review, elementTypes: [Function], relationshipTypes: [], stakeholders: [IT], concerns: [], purposes: [Inspecting]}
""");
    var result = adapter.translate(temp, null, null);
    assertTrue(result.xml().contains("xsi:type=\"BusinessFunction\""));
    assertEquals(
        ArchitectureExchange.load(temp), adapter.review(result.xml(), null).architecture());
  }

  @Test
  void allLayerChoicesAreReversible() throws Exception {
    for (var type : AmeffCompatibility.COMMON) {
      for (String choice : AmeffCompatibility.options(type)) {
        workspace("elements: [{id: read, type: " + type + ", name: Example}]\nrelationships: []");
        var result = adapter.translate(temp, CONFIG.replace("ApplicationFunction", choice), null);
        assertTrue(result.xml().contains("xsi:type=\"" + choice + "\""));
        assertEquals(
            ArchitectureExchange.load(temp), adapter.review(result.xml(), null).architecture());
      }
    }
  }

  @Test
  void xsdAndReviewUseTheSameProjectionWhenSchemasAreConfigured() throws Exception {
    String dir = System.getenv("ARCHCONTEXT_AMEFF_SCHEMA_DIR");
    if (dir == null) return;
    var schemas = Path.of(dir);
    var result = adapter.translate(Path.of("examples/loyalty"), null, schemas);
    assertTrue(result.report().schemaValidated());
    assertEquals(1, adapter.review(result.xml(), schemas).architecture().impacts().size());
  }
}
