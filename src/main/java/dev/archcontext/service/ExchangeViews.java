package dev.archcontext.service;

import static dev.archcontext.service.ArchitectureExchange.*;
import static dev.archcontext.service.WorkspaceFormatService.*;

import java.io.IOException;
import java.util.*;
import javax.xml.stream.XMLStreamWriter;
import org.w3c.dom.Element;

/** Maps a single occurrence per element to a flat diagram. Visual IDs are local to exchange. */
final class ExchangeViews {
  private ExchangeViews() {}

  static void checkPoint(Viewpoint p) throws IOException {
    if (!Set.of("Designing","Deciding","Informing").containsAll(p.purposes())
        || !Set.of("Details","Coherence","Overview").containsAll(p.content()))
      throw new IOException("Unsupported AMEFF viewpoint classification: "+p.id());
    Set<String> represented=new HashSet<>();
    for (String concern : p.concerns())
      represented.addAll(p.stakeholdersByConcern().getOrDefault(concern,p.stakeholders()));
    if (!represented.containsAll(p.stakeholders()))
      throw new IOException("AMEFF requires a concern for each stakeholder: "+p.id());
  }

  static void write(XMLStreamWriter w,Architecture graph,Set<String> ids) throws Exception {
    if (graph.viewpoints().isEmpty()) return;
    w.writeStartElement("views");
    w.writeStartElement("viewpoints");
    for (var p : graph.viewpoints()) {
      w.writeStartElement("viewpoint");
      w.writeAttribute("identifier",p.id());
      field(w,"name",p.name());
      for (String concern : p.concerns()) {
        w.writeStartElement("concern");
        field(w,"label",concern);
        var audience=p.stakeholdersByConcern().getOrDefault(concern,p.stakeholders());
        if (!audience.isEmpty()) {
          w.writeStartElement("stakeholders");
          for (String label : audience) {
            w.writeStartElement("stakeholder");
            field(w,"label",label);
            w.writeEndElement();
          }
          w.writeEndElement();
        }
        w.writeEndElement();
      }
      if (!p.purposes().isEmpty()) field(w,"viewpointPurpose",String.join(" ",p.purposes()));
      if (!p.content().isEmpty()) field(w,"viewpointContent",String.join(" ",p.content()));
      for (String type : p.elementTypes()) {
        w.writeEmptyElement("allowedElementType");
        w.writeAttribute("type",type);
      }
      for (String type : p.relationshipTypes()) {
        w.writeEmptyElement("allowedRelationshipType");
        w.writeAttribute("type",type);
      }
      w.writeEndElement();
    }
    w.writeEndElement();
    if (!graph.views().isEmpty()) {
      Map<String,Relationship> edges=new HashMap<>();
      for (var r : graph.relationships()) edges.put(r.id(),r);
      w.writeStartElement("diagrams");
      for (var v : graph.views()) writeDiagram(w,v,edges,ids);
      w.writeEndElement();
    }
    w.writeEndElement();
  }

  private static void writeDiagram(XMLStreamWriter w,View v,Map<String,Relationship> edges,
                                   Set<String> ids) throws Exception {
    w.writeStartElement("view");
    w.writeAttribute("identifier",v.id());
    w.writeAttribute("xsi",XSI,"type","Diagram");
    w.writeAttribute("viewpointRef",v.viewpoint());
    field(w,"name",v.name());
    Map<String,String> nodes=new HashMap<>();
    int seq=0;
    for (String ref : v.elements()) {
      String id;
      do { id=v.id()+"-node-"+(++seq); } while (!ids.add(id));
      int index=nodes.size();
      nodes.put(ref,id);
      Bounds b=v.layout().getOrDefault(ref,new Bounds(30+220*(index%4),30+120*(index/4),170,70));
      w.writeEmptyElement("node");
      w.writeAttribute("identifier",id);
      w.writeAttribute("xsi",XSI,"type","Element");
      w.writeAttribute("elementRef",ref);
      w.writeAttribute("x",Integer.toString(b.x()));
      w.writeAttribute("y",Integer.toString(b.y()));
      w.writeAttribute("w",Integer.toString(b.width()));
      w.writeAttribute("h",Integer.toString(b.height()));
    }
    for (String ref : v.relationships()) {
      Relationship r=edges.get(ref);
      if (!nodes.containsKey(r.source()) || !nodes.containsKey(r.target()))
        throw new IOException("Diagram requires element endpoints: "+ref);
      String id;
      do { id=v.id()+"-edge-"+(++seq); } while (!ids.add(id));
      w.writeEmptyElement("connection");
      w.writeAttribute("identifier",id);
      w.writeAttribute("xsi",XSI,"type","Relationship");
      w.writeAttribute("relationshipRef",ref);
      w.writeAttribute("source",nodes.get(r.source()));
      w.writeAttribute("target",nodes.get(r.target()));
    }
    w.writeEndElement();
  }

  static void read(Element views,List<Viewpoint> points,List<View> diagrams,
                   List<Relationship> relationships,Set<String> ids) throws IOException {
    Map<String,Relationship> edges=new HashMap<>();
    for (var r : relationships) edges.put(r.id(),r);
    var sections=ordered(views,"viewpoints","diagrams");
    for (Element section : sections) {
      attributes(section);
      boolean definitions=section.getLocalName().equals("viewpoints");
      for (Element item : entries(section,definitions?"viewpoint":"view")) {
        if (definitions) points.add(readPoint(item));
        else diagrams.add(readDiagram(item,edges,ids));
      }
    }
  }

  private static Viewpoint readPoint(Element p) throws IOException {
    attributes(p,"identifier");
    String name=null;
    List<String> types=new ArrayList<>(),links=new ArrayList<>();
    List<String> purposes=List.of(),content=List.of();
    Map<String,List<String>> mapping=new LinkedHashMap<>();
    Set<String> audience=new LinkedHashSet<>();
    for (Element e : ordered(p,"name","concern","viewpointPurpose","viewpointContent",
                            "allowedElementType","allowedRelationshipType")) {
      switch (e.getLocalName()) {
        case "name" -> name=scalar(e);
        case "concern" -> {
          attributes(e);
          var parts=ordered(e,"label","stakeholders");
          String label=firstText(parts,"label");
          List<String> people=new ArrayList<>();
          if (parts.size()>1) {
            Element group=parts.get(1);
            attributes(group);
            for (Element person : entries(group,"stakeholder")) {
              attributes(person);
              people.add(firstText(ordered(person,"label"),"label"));
            }
          }
          if (mapping.put(label,people)!=null) throw new IOException("Duplicate concern: "+label);
          audience.addAll(people);
        }
        case "viewpointPurpose" -> purposes=List.of(scalar(e).strip().split("\\s+"));
        case "viewpointContent" -> content=List.of(scalar(e).strip().split("\\s+"));
        default -> {
          attributes(e,"type");
          if (!children(e).isEmpty()) throw new IOException("Expected an empty type restriction");
          (e.getLocalName().equals("allowedElementType")?types:links).add(e.getAttribute("type"));
        }
      }
    }
    var concerns=List.copyOf(mapping.keySet());
    var people=List.copyOf(audience);
    mapping.values().removeIf(people::equals);
    return new Viewpoint(p.getAttribute("identifier"),name,people,concerns,types,links,mapping,purposes,content);
  }

  private static View readDiagram(Element v,Map<String,Relationship> edges,Set<String> ids)
      throws IOException {
    attributes(v,"identifier","xsi:type","viewpointRef");
    if (v.hasAttributeNS(XSI,"type") && !"Diagram".equals(v.getAttributeNS(XSI,"type")))
      throw new IOException("Expected a Diagram");
    if (v.getAttribute("viewpointRef").isBlank()) throw new IOException("Diagram needs a viewpointRef");
    var parts=ordered(v,"name","node","connection");
    String name=firstText(parts,"name");
    Map<String,String> refs=new LinkedHashMap<>();
    Map<String,Bounds> layout=new LinkedHashMap<>();
    List<String> links=new ArrayList<>();
    for (Element item : parts.subList(1,parts.size())) {
      String id=item.getAttribute("identifier");
      identifier(id,ids);
      if (!children(item).isEmpty()) throw new IOException("Unsupported diagram details: "+id);
      if (item.getLocalName().equals("node")) {
        attributes(item,"identifier","xsi:type","elementRef","x","y","w","h");
        if (!"Element".equals(item.getAttributeNS(XSI,"type"))) throw new IOException("Expected Element node");
        String ref=item.getAttribute("elementRef");
        if (layout.containsKey(ref)) throw new IOException("Repeated element in diagram: "+ref);
        refs.put(id,ref);
        layout.put(ref,new Bounds(number(item,"x"),number(item,"y"),number(item,"w"),number(item,"h")));
      } else {
        attributes(item,"identifier","xsi:type","relationshipRef","source","target");
        Relationship r=edges.get(item.getAttribute("relationshipRef"));
        if (!"Relationship".equals(item.getAttributeNS(XSI,"type")) || r==null
            || !r.source().equals(refs.get(item.getAttribute("source")))
            || !r.target().equals(refs.get(item.getAttribute("target"))))
          throw new IOException("Diagram connection conflicts with model: "+id);
        links.add(r.id());
      }
    }
    return new View(v.getAttribute("identifier"),v.getAttribute("viewpointRef"),
        List.copyOf(refs.values()),links,name,layout);
  }

  private static int number(Element e,String key) throws IOException {
    try { return Integer.parseInt(e.getAttribute(key)); }
    catch (NumberFormatException ex) { throw new IOException("Invalid node "+key,ex); }
  }

  private static String firstText(List<Element> parts,String key) throws IOException {
    if (parts.isEmpty() || !parts.getFirst().getLocalName().equals(key)) throw new IOException("Missing "+key);
    return scalar(parts.getFirst());
  }

  private static List<Element> entries(Element e,String tag) throws IOException {
    var items=children(e);
    if (items.isEmpty() || items.stream().anyMatch(i->!tag.equals(i.getLocalName())))
      throw new IOException("Expected "+tag+" in "+e.getLocalName());
    return items;
  }

  private static List<Element> ordered(Element e,String... fields) throws IOException {
    var items=children(e);
    int last=-1;
    for (Element item : items) {
      String tag=item.getLocalName();
      int position=List.of(fields).indexOf(tag);
      if (position<0 || position<last || (position==last && !Set.of("concern","allowedElementType",
          "allowedRelationshipType","node","connection").contains(tag)))
        throw new IOException("Unsupported, repeated or misplaced field: "+tag);
      last=position;
    }
    return items;
  }
}
