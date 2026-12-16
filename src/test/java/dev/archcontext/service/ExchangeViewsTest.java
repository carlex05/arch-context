package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ExchangeViewsTest {
  @TempDir Path temp;
  final ArchitectureExchange adapter=new ArchitectureExchange();
  final Path example=Path.of("examples/architecture-views");

  @Test void exportsAndReimportsDiagramWithViewpointAndCoordinates() throws Exception {
    Path first=temp.resolve("first.xml"),second=temp.resolve("second.xml");
    Path manifest=Files.createDirectory(temp.resolve(".archcontext")).resolve(MANIFEST);
    adapter.exportModel(example,first,true);
    adapter.importModel(first,manifest);
    var graph=new WorkspaceFormatService().read(temp).architecture();
    assertEquals(new WorkspaceFormatService().read(example).architecture().viewpoints(),graph.viewpoints());
    assertEquals(new Bounds(250,30,170,70),graph.views().getFirst().layout().get("speed"));
    var service=new ArchitectureContextService();
    assertEquals(service.forView(example,"loyalty-impact"),service.forView(temp,"loyalty-impact"));
    adapter.exportModel(temp,second,true);
    assertEquals(-1,Files.mismatch(first,second));
  }

  @Test void differentAudiencesAreNotCollapsed() throws Exception {
    var point=new Viewpoint("p","Impact & cost",List.of("Product","Ops"),List.of("Revenue","Cost"),
        List.of("Goal"),List.of(),Map.of("Revenue",List.of("Product"),"Cost",List.of("Ops")),
        List.of("Designing"),List.of("Overview","Details"));
    var graph=new Architecture(List.of(),List.of(),List.of(point),List.of());
    Path file=Files.write(temp.resolve("views.xml"),ArchitectureExchange.xml(graph));
    assertEquals(graph,ArchitectureExchange.parse(file));
  }

  @Test void rejectsDamagedOrUnsupportedDiagramsBeforeWriting() throws Exception {
    Path input=temp.resolve("model.xml"),output=temp.resolve("out.yaml");
    adapter.exportModel(example,input,true);
    String xml=Files.readString(input);
    for (String invalid : List.of(xml.replace("target=\"loyalty-impact-node-2\"","target=\"loyalty-impact-node-1\""),
        xml.replace("w=\"170\"","w=\"0\""),xml.replace("viewpointRef=\"motivation\"","viewpointRef=\"unknown\""),
        xml.replace("loyalty-impact-node-1","credit"),xml.replace("</view>","<style/></view>"),
        xml.replace("Deciding","Invalid"))) {
      assertNotEquals(xml,invalid);
      Files.writeString(input,invalid);
      assertThrows(IOException.class,()->adapter.importModel(input,output));
      assertFalse(Files.exists(output));
    }
  }

  @Test void missingSchemasCannotProduceAnUncheckedOutput() {
    Path out=temp.resolve("out.xml");
    assertThrows(IOException.class,()->adapter.exportModel(example,out,true,temp));
    assertFalse(Files.exists(out));
  }
}
