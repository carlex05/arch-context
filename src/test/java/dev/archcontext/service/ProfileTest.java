package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class ProfileTest {
  @TempDir Path temp;
  final Path root=Path.of("examples/loyalty");
  final ArchitectureContextService service=new ArchitectureContextService();

  @Test void boundedInferenceAndProvenance() throws Exception {
    assertTrue(service.derive(root,"loyalty",2,false).stream()
        .noneMatch(r -> r.source().equals("app") && r.target().equals("retention")));
    var result=service.derive(root,"loyalty",3,false).stream()
        .filter(r -> r.source().equals("app") && r.target().equals("retention")).findFirst().orElseThrow();
    assertEquals(Set.of("implements","enables","contributes"),Set.copyOf(result.evidence()));
    assertFalse(result.potential());
    assertEquals(3,service.forView(root,"loyalty").relationships().size());
    assertThrows(IllegalArgumentException.class,()->service.derive(root,"loyalty",99,true));
  }

  @Test void semanticScopeAndObservations() throws Exception {
    assertEquals(1,service.neighborhood(root,"app",0).elements().size());
    assertEquals(3,service.neighborhood(root,"app",2).elements().size());
    assertEquals(4,service.neighborhood(root,"app",3).elements().size());
    var impact=service.businessImpact(root,"retention").getFirst();
    assertEquals(68,impact.observations().getFirst().value().intValueExact());
    assertEquals(impact,service.businessImpact(root,"credit").getFirst());
    assertTrue(service.businessImpact(root,"speed").isEmpty());
  }

  @Test void nativeSnapshotIsStandaloneAndXmlFailsClosed() throws Exception {
    Path dir=Files.createDirectory(temp.resolve(".archcontext"));
    var adapter=new ArchitectureExchange();
    adapter.exportModel(root,dir.resolve(MANIFEST),false);
    assertEquals(service.forView(root,"loyalty"),service.forView(temp,"loyalty"));
    assertEquals(service.businessImpact(root,"credit"),service.businessImpact(temp,"credit"));
    assertThrows(IOException.class,()->adapter.exportModel(root,temp.resolve("test.xml"),true));
    assertFalse(Files.exists(temp.resolve("test.xml")));
  }

  @Test void rejectsUntrustedSourcesAndDuplicates() throws Exception {
    Path folder=Files.createDirectories(temp.resolve(".archcontext/architecture"));
    Files.writeString(folder.resolve("one.yaml"),"elements: []");
    for (String files : List.of("architecture/../secret.yaml","architecture/missing.yaml",
        "architecture/one.yaml, architecture/one.yaml","/etc/passwd")) {
      Files.writeString(folder.getParent().resolve(MANIFEST),
          "formatVersion: '1.0'\nmetamodel: ArchiMate\nmetamodelVersion: '4'\narchitecture:\n  elements: []\n  relationships: []\n  sources: ["+files+"]\n");
      assertThrows(IOException.class,()->new WorkspaceFormatService().read(temp));
    }
  }

  @Test void invalidAttributesAndEvidenceFailValidation() throws Exception {
    Path folder=Files.createDirectories(temp.resolve(".archcontext"));
    new ArchitectureExchange().exportModel(root,folder.resolve(MANIFEST),false);
    String original=Files.readString(folder.resolve(MANIFEST));
    for (String mutated : List.of(original.replace("publicApi: false","publicApi: 123"),
        original.replace("demo:illustrative-cohort",""),original.replace("2026-12-01","2026-13-01"))) {
      assertNotEquals(original,mutated);
      Files.writeString(folder.resolve(MANIFEST),mutated);
      assertFalse(new ComplianceReport().inspect(temp).workspaceValid());
    }
  }

  @Test void completeElementPairRegressionAgainstReviewedDigest() throws Exception {
    // Independent digest of the 42 x 42 B.5 element grid. The shared G symbol is
    // expanded to both Composition and Aggregation, separately from link endpoints.
    var digest=java.security.MessageDigest.getInstance("SHA-256");
    var types=Metamodel.TYPES.values().stream().filter(t -> t.aspect()!=Metamodel.Aspect.CONNECTOR)
        .map(Metamodel.Type::name).sorted().toList();
    for (String from : types) for (String to : types) for (String kind : new TreeSet<>(Metamodel.LINKS)) {
      String state=ArchitectureRules.allowed(from,kind,to,true) ? "D"
          : ArchitectureRules.allowed(from,kind,to,false) ? "I" : "X";
      digest.update((from+" "+to+" "+kind+" "+state+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    assertEquals("966a89a8e76b387997751472e1ab3de34aacc234b80d272fea8cdc841c3a3c86",
        HexFormat.of().formatHex(digest.digest()));
  }

  @Test void cycleDoesNotCreateReflexiveOrUnboundedProofs() {
    var nodes=List.of(new Element("a","Process","a",null),new Element("b","Process","b",null),
        new Element("c","Process","c",null));
    var links=List.of(new Relationship("x","Triggering","a","b"),
        new Relationship("y","Triggering","b","c"),new Relationship("z","Triggering","c","a"));
    var results=InferenceEngine.derive(new ArchitectureContextService.Context("4",nodes,links,List.of()),32,true);
    assertEquals(3,results.size());
    assertTrue(results.stream().noneMatch(r -> r.source().equals(r.target())));
  }

  @Test void potentialEdgesNeverBecomePremises() {
    var nodes=List.of("a","b","c","d").stream().map(n->new Element(n,"Process",n,null)).toList();
    var edges=List.of(new Relationship("x","Flow","a","b"),new Relationship("y","Flow","b","c"),
        new Relationship("z","Flow","c","d"));
    var ctx=new ArchitectureContextService.Context("4",nodes,edges,List.of());
    assertTrue(InferenceEngine.derive(ctx,8,false).isEmpty());
    var results=InferenceEngine.derive(ctx,8,true);
    assertEquals(2,results.size());
    assertTrue(results.stream().allMatch(r->r.potential() && r.evidence().size()==2));
  }

  @Test void profileIsNotCertification() {
    var report=new ComplianceReport().inspect(root);
    assertTrue(report.workspaceValid(),report.errors().toString());
    assertFalse(report.conformanceVerified());
    assertEquals(19404,report.combinations().values().stream().mapToInt(Integer::intValue).sum());
    assertEquals(44,Metamodel.TYPES.size());
    assertEquals(11,Metamodel.LINKS.size());
  }

  @Test void selfHostedSpecificationsAreValid() throws Exception {
    var validation=new WorkspaceValidator().validateWorkspace(Path.of("."),true);
    assertEquals(List.of(),validation.errors());
    for (int i=1;i<=5;i++)
      assertEquals(2,service.forSpec(Path.of("."),"SPEC-AM4-00"+i).elements().size());
  }
}
