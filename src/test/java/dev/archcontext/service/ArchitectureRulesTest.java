package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ArchitectureRulesTest {
  @TempDir Path root;

  static Element node(String id,String type) {
    return new Element(id,type,"A & B <"+id+">","Descripción");
  }
  static Relationship edge(String id,String type,String a,String b) {
    return new Relationship(id,type,a,b);
  }
  static void check(Architecture graph) throws Exception {
    ArchitectureRules.validate(graph.elements(),graph.relationships(),graph);
  }

  @Test void matrixDistinguishesDirectionsAndDerivedOnly() throws Exception {
    assertTrue(ArchitectureRules.allowed("ApplicationComponent","Realization","Requirement",true));
    assertFalse(ArchitectureRules.allowed("Requirement","Realization","ApplicationComponent",true));
    assertFalse(ArchitectureRules.allowed("Requirement","Realization","Goal",true));
    assertTrue(ArchitectureRules.allowed("Requirement","Realization","Goal",false));
    assertFalse(ArchitectureRules.allowed("Goal","Access","Goal",false));
    assertTrue(ArchitectureRules.allowed("Grouping","Aggregation","QualifiedRelationship",true));
    assertTrue(ArchitectureRules.allowed("QualifiedRelationship","Association","Goal",true));
    assertThrows(IOException.class,()->check(new Architecture(List.of(node("r","Requirement"),
        node("g","Goal")),List.of(edge("link","Realization","r","g")))));
  }

  @Test void validatesJunctionChains() throws Exception {
    var nodes=List.of(node("a","Process"),node("j","AndJunction"),node("k","OrJunction"),
        node("b","Process"),node("c","Event"));
    var edges=new ArrayList<>(List.of(edge("1","Triggering","a","j"),edge("2","Triggering","j","k"),
        edge("3","Triggering","k","b"),edge("4","Triggering","k","c")));
    check(new Architecture(nodes,edges));
    edges.set(3,edge("4","Flow","k","c"));
    assertThrows(IOException.class,()->check(new Architecture(nodes,edges)));
    edges.set(3,edge("4","Triggering","k","c"));
    edges.removeFirst();
    assertThrows(IOException.class,()->check(new Architecture(nodes,edges)));
  }

  @Test void junctionCannotBypassTypeRules() {
    var nodes=List.of(node("a","Goal"),node("j","OrJunction"),node("b","DataObject"));
    assertThrows(IOException.class,()->check(new Architecture(nodes,
        List.of(edge("r","Access","a","j"),edge("s","Access","j","b")))));
  }

  @Test void checksBothMultiplicityBounds() throws Exception {
    for (String valid : List.of("*","1","0..1","1..*","2..5","0..*"))
      ArchitectureRules.multiplicity(valid,"Goal");
    for (String invalid : List.of("0","3..2","1..1","-1","1...2","*..1",""))
      assertThrows(IOException.class,()->ArchitectureRules.multiplicity(invalid,"Goal"));
    assertThrows(IOException.class,()->ArchitectureRules.multiplicity("*","AndJunction"));
  }

  @Test void validatesViewAndDerivesWithEvidence() throws Exception {
    var nodes=List.of(node("r","Requirement"),node("o","Outcome"),node("g","Goal"));
    var links=List.of(edge("x","Realization","r","o"),edge("y","Realization","o","g"));
    var point=new Viewpoint("p","Impact",List.of("Owner"),List.of("Retention"),
        List.of("Requirement","Outcome","Goal"),List.of("Realization"));
    var view=new View("v","p",List.of("r","o","g"),List.of("x","y"));
    var graph=new Architecture(nodes,links,List.of(point),List.of(view));
    Path dir=Files.createDirectory(root.resolve(".archcontext"));
    YAML.writeValue(dir.resolve(MANIFEST).toFile(),new Manifest("1.0","ArchiMate","4",graph));
    assertEquals(List.of(new ArchitectureRules.Inference("r","Realization","g","DR2",false,
        List.of("x","y"))),new ArchitectureContextService().derive(root,"v"));
    assertThrows(IOException.class,()->check(new Architecture(nodes,links,List.of(point),
        List.of(new View("v","p",List.of("r","o"),List.of("x","y"))))));
  }

  @Test void checksAllTwentyInferencePatterns() throws Exception {
    var nodes=List.of(node("a","Capability"),node("b","Capability"),node("c","Capability"));
    var kinds=List.of("Composition","Aggregation","Specialization","Serving","Flow","Triggering");
    Set<String> rules=new HashSet<>();
    for (String first:kinds) for (String second:kinds)
      for (String start:List.of("a","b")) for (boolean reverse:List.of(true,false)) {
        var edges=List.of(edge("x",first,"a","b"),edge("y",second,reverse?"c":start,reverse?start:"c"));
        check(new Architecture(nodes,edges));
        var result=ArchitectureRules.derive(new ArchitectureContextService.Context("4",nodes,edges,List.of()));
        for (var r:result) {
          assertEquals(r.rule().startsWith("P"),r.potential());
          rules.add(r.rule());
        }
      }
    var grouping=List.of(node("a","Grouping"),node("b","ApplicationComponent"),node("c","Requirement"));
    var edges=List.of(edge("x","Aggregation","a","b"),edge("y","Realization","a","c"));
    check(new Architecture(grouping,edges));
    for (var r:ArchitectureRules.derive(new ArchitectureContextService.Context("4",grouping,edges,List.of())))
      rules.add(r.rule());
    for (int i=1;i<=8;i++) assertTrue(rules.contains("DR"+i),rules.toString());
    for (int i=1;i<=12;i++) assertTrue(rules.contains("PDR"+i),rules.toString());
  }

  @Test void xmlRoundTripAndOutputCollision() throws Exception {
    var graph=new Architecture(List.of(node("a","ApplicationComponent"),node("b","Requirement")),
        List.of(edge("r","Realization","a","b")));
    Path xml=Files.write(root.resolve("model.xml"),ArchitectureExchange.xml(graph));
    assertEquals(graph,ArchitectureExchange.parse(xml));
    Path target=root.resolve("candidate.yaml");
    new ArchitectureExchange().importModel(xml,target);
    assertEquals(graph,YAML.readValue(target.toFile(),Manifest.class).architecture());
    assertThrows(FileAlreadyExistsException.class,()->new ArchitectureExchange().importModel(xml,target));
  }

  @Test void refusesXmlLossAndDoctype() throws Exception {
    assertThrows(IOException.class,()->ArchitectureExchange.xml(
        new Architecture(List.of(node("a","Process")),List.of())));
    var graph=new Architecture(List.of(node("a","Goal"),node("b","Goal")),
        List.of(new Relationship("r","Association","a","b","1","*")));
    assertThrows(IOException.class,()->ArchitectureExchange.xml(graph));
    Path file=Files.writeString(root.resolve("model.xml"),"<!DOCTYPE model><model/>");
    assertThrows(org.xml.sax.SAXException.class,()->ArchitectureExchange.parse(file));
  }

  @Test void projectsExplicitComponentTypeOnly() throws Exception {
    Path dir=Files.createDirectories(root.resolve(".archcontext/specs")).getParent();
    Files.writeString(dir.resolve("repositories.yaml"),"""
        repositories:
          - id: api
            components:
              - {id: web, name: Web, type: ApplicationComponent}
              - {id: unknown, name: Other, type: backend}
        """);
    Files.writeString(dir.resolve("specs/s.yaml"),"""
        spec:
          id: S
          affectedComponents:
            - {repositoryId: api, componentId: web}
        """);
    new WorkspaceFormatService().migrateOnStartup(root);
    var context=new ArchitectureContextService().forSpec(root,"S");
    assertEquals(1,context.elements().size());
    assertEquals("Web",context.elements().getFirst().name());
    assertEquals(2,context.provenance().size());
  }
}
