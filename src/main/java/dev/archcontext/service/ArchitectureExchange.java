package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.stream.*;
import org.w3c.dom.Node;

/** AMEFF adapter. Never merge into a live workspace implicitly. */
public final class ArchitectureExchange {
  static final String NS = "http://www.opengroup.org/xsd/archimate/3.0/";
  static final String XSI = XMLConstants.W3C_XML_SCHEMA_INSTANCE_NS_URI;
  private static final Set<String> V4_ONLY = Set.of("Service","Function","Process","Event","Role","Collaboration");

  public void exportModel(Path root, Path output, boolean xml) throws Exception {
    exportModel(root,output,xml,null);
  }

  public void exportModel(Path root, Path output, boolean xml, Path schemaDir) throws Exception {
    if (!xml && schemaDir!=null) throw new IOException("--schema-dir requires --ameff for export");
    Manifest manifest = new WorkspaceFormatService().read(root);
    var context = new ArchitectureContextService().model(root,manifest);
    Architecture graph = new Architecture(context.elements(),context.relationships(),
        manifest.architecture().viewpoints(),manifest.architecture().views(),List.of(),
        manifest.architecture().profiles(),manifest.architecture().impacts());
    byte[] data = xml ? xml(graph) : YAML.writeValueAsBytes(wrap(graph));
    if (schemaDir!=null) ExchangeSchema.validate(document(new ByteArrayInputStream(data)),schemaDir);
    writeNew(output,data);
  }

  public void importModel(Path input, Path output) throws Exception {
    importModel(input,output,null);
  }

  public void importModel(Path input, Path output, Path schemaDir) throws Exception {
    Architecture graph = parse(input,schemaDir);
    writeNew(output,YAML.writeValueAsBytes(wrap(graph)));
  }

  private static void writeNew(Path output, byte[] data) throws IOException {
    Files.write(output,data,StandardOpenOption.CREATE_NEW);
  }

  private static Manifest wrap(Architecture graph) {
    return new Manifest(FORMAT,METAMODEL,METAMODEL_VERSION,graph);
  }

  static byte[] xml(Architecture graph) throws Exception {
    var ids = compatible(graph,"archcontext-model");
    var out = new ByteArrayOutputStream();
    XMLStreamWriter w = XMLOutputFactory.newFactory().createXMLStreamWriter(out,"UTF-8");
    w.writeStartDocument("UTF-8","1.0");
    w.writeStartElement("model");
    w.writeDefaultNamespace(NS);
    w.writeNamespace("xsi",XSI);
    w.writeAttribute("identifier","archcontext-model");
    field(w,"name","ArchContext");
    if (!graph.elements().isEmpty()) {
      w.writeStartElement("elements");
      for (var e : graph.elements()) {
        w.writeStartElement("element");
        w.writeAttribute("identifier",e.id());
        w.writeAttribute("xsi",XSI,"type",e.type());
        field(w,"name",e.name());
        if (e.documentation()!=null) field(w,"documentation",e.documentation());
        w.writeEndElement();
      }
      w.writeEndElement();
    }
    if (!graph.relationships().isEmpty()) {
      w.writeStartElement("relationships");
      for (var r : graph.relationships()) {
        w.writeStartElement("relationship");
        w.writeAttribute("identifier",r.id());
        w.writeAttribute("xsi",XSI,"type",r.type());
        w.writeAttribute("source",r.source());
        w.writeAttribute("target",r.target());
        w.writeEndElement();
      }
      w.writeEndElement();
    }
    ExchangeViews.write(w,graph,ids);
    w.writeEndElement();
    w.writeEndDocument();
    w.close();
    return out.toByteArray();
  }

  static void field(XMLStreamWriter w,String tag,String value) throws Exception {
    if (value.codePoints().anyMatch(c -> c!=9 && c!=10 && (c<32 || c==0xfffe || c==0xffff)))
      throw new IOException("Cannot represent text losslessly in XML 1.0");
    w.writeStartElement(tag);
    w.writeCharacters(value);
    w.writeEndElement();
  }

  private static Set<String> compatible(Architecture graph,String modelId) throws IOException {
    if (!graph.profiles().isEmpty() || !graph.impacts().isEmpty()
        || graph.elements().stream().anyMatch(e -> e.profile()!=null || !e.attributes().isEmpty()))
      throw new IOException("Profiles and impact data require native YAML exchange");
    Set<String> ids = new HashSet<>();
    identifier(modelId,ids);
    for (var e : graph.elements()) {
      identifier(e.id(),ids);
      if (!ArchitectureContextService.TYPES.contains(e.type()) || V4_ONLY.contains(e.type())
          || e.name()==null || e.name().isBlank())
        throw new IOException("Unsupported shared AMEFF element: "+e.id()+" "+e.type());
    }
    for (var r : graph.relationships()) {
      identifier(r.id(),ids);
      if (r.sourceMultiplicity()!=null || r.targetMultiplicity()!=null)
        throw new IOException("Multiplicity requires native YAML exchange: "+r.id());
    }
    ArchitectureRules.validate(graph.elements(),graph.relationships(),graph);
    for (var point : graph.viewpoints()) {
      identifier(point.id(),ids);
      if (!Collections.disjoint(point.elementTypes(),V4_ONLY))
        throw new IOException("Unsupported AMEFF viewpoint types: "+point.id());
      ExchangeViews.checkPoint(point);
    }
    for (var view : graph.views()) identifier(view.id(),ids);
    return ids;
  }

  static void identifier(String id, Set<String> ids) throws IOException {
    if (!id.matches("[A-Za-z_][A-Za-z0-9._-]*") || !ids.add(id))
      throw new IOException("Duplicate or unsupported XML identifier: "+id);
  }

  private static org.w3c.dom.Document document(InputStream input) throws Exception {
    DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
    f.setNamespaceAware(true);
    f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
    f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true);
    f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD,"");
    f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
    f.setXIncludeAware(false);
    return f.newDocumentBuilder().parse(input);
  }

  static Architecture parse(Path input) throws Exception {
    return parse(input,null);
  }

  private static Architecture parse(Path input,Path schemaDir) throws Exception {
    org.w3c.dom.Document doc;
    try (var stream=Files.newInputStream(input)) { doc=document(stream); }
    if (schemaDir!=null) ExchangeSchema.validate(doc,schemaDir);
    var root=doc.getDocumentElement();
    if (!NS.equals(root.getNamespaceURI()) || !"model".equals(root.getLocalName()))
      throw new IOException("Expected AMEFF 3.x model");
    attributes(root,"identifier","xsi:schemaLocation");
    if (root.getAttribute("identifier").isBlank()) throw new IOException("Missing model identifier");
    List<Element> elements = new ArrayList<>();
    List<Relationship> edges = new ArrayList<>();
    org.w3c.dom.Element views=null;
    Set<String> seen = new HashSet<>();
    for (var section : children(root)) {
      if (!seen.add(section.getLocalName())) throw new IOException("Repeated model section");
      if ("name".equals(section.getLocalName())) { scalar(section); continue; }
      attributes(section);
      if ("views".equals(section.getLocalName())) { views=section; continue; }
      boolean nodes = "elements".equals(section.getLocalName());
      if (!nodes && !"relationships".equals(section.getLocalName()))
        throw new IOException("Unsupported model section: "+section.getLocalName());
      for (var entry : children(section)) {
        String id = entry.getAttribute("identifier");
        if (id.equals(root.getAttribute("identifier"))) throw new IOException("Duplicate model ID");
        String type = entry.getAttributeNS(XSI,"type");
        if (nodes && "element".equals(entry.getLocalName())) {
          attributes(entry,"identifier","xsi:type");
          Map<String,String> values = new HashMap<>();
          for (var item : children(entry)) {
            String tag=item.getLocalName();
            if (!Set.of("name","documentation").contains(tag) || values.put(tag,scalar(item))!=null)
              throw new IOException("Unsupported or duplicate element field: "+tag);
          }
          elements.add(new Element(id,type,values.get("name"),values.get("documentation")));
        } else if (!nodes && "relationship".equals(entry.getLocalName()) && children(entry).isEmpty()) {
          attributes(entry,"identifier","xsi:type","source","target");
          edges.add(new Relationship(id,type,entry.getAttribute("source"),entry.getAttribute("target")));
        } else throw new IOException("Unsupported AMEFF entry: "+id);
      }
    }
    if (!seen.contains("name")) throw new IOException("Missing model name");
    List<Viewpoint> points = new ArrayList<>();
    List<View> diagrams = new ArrayList<>();
    Set<String> visualIds = new HashSet<>();
    if (views!=null) ExchangeViews.read(views,points,diagrams,edges,visualIds);
    Architecture graph = new Architecture(elements,edges,points,diagrams);
    var ids=compatible(graph,root.getAttribute("identifier"));
    for (String id : visualIds) identifier(id,ids);
    return graph;
  }

  static void attributes(org.w3c.dom.Element element,String... allowed) throws IOException {
    var attrs = element.getAttributes();
    for (int i=0;i<attrs.getLength();i++) {
      Node attr=attrs.item(i);
      if (XMLConstants.XMLNS_ATTRIBUTE_NS_URI.equals(attr.getNamespaceURI())) continue;
      String name = XSI.equals(attr.getNamespaceURI()) ? "xsi:"+attr.getLocalName() : attr.getNodeName();
      if (!List.of(allowed).contains(name)) throw new IOException("Unsupported XML attribute: "+name);
    }
  }

  static String scalar(org.w3c.dom.Element e) throws IOException {
    attributes(e);
    if (e.getElementsByTagName("*").getLength()!=0) throw new IOException("Expected plain text");
    return e.getTextContent();
  }

  static List<org.w3c.dom.Element> children(org.w3c.dom.Element e) throws IOException {
    List<org.w3c.dom.Element> result = new ArrayList<>();
    for (Node n=e.getFirstChild();n!=null;n=n.getNextSibling()) {
      if (n instanceof org.w3c.dom.Element child && NS.equals(child.getNamespaceURI())) result.add(child);
      else if (n.getNodeType()!=Node.COMMENT_NODE && !(n.getNodeType()==Node.TEXT_NODE && n.getTextContent().isBlank()))
        throw new IOException("Unsupported XML content in "+e.getLocalName());
    }
    return result;
  }
}
