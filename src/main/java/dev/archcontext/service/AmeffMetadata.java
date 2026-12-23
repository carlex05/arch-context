package dev.archcontext.service;

import static dev.archcontext.service.ArchitectureExchange.*;
import static dev.archcontext.service.WorkspaceFormatService.*;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import java.io.*;
import java.util.*;
import javax.xml.stream.XMLStreamWriter;
import org.w3c.dom.Element;

/** Only data without a portable representation. Never shadow the graph or diagram coordinates. */
record AmeffMetadata(
    List<Profile> profiles,
    List<Impact> impacts,
    Map<String, Details> elements,
    Map<String, Limits> relationships,
    Map<String, Viewpoint> viewpoints) {
  record Details(String profile, Map<String, Object> attributes) {}

  record Limits(String source, String target) {}

  static final String NAME = "ArchContext.extensions.v1";
  private static final ObjectMapper JSON =
      new ObjectMapper()
          .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
          .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
          .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES);

  static AmeffMetadata from(Architecture g) {
    var nodes = new LinkedHashMap<String, Details>();
    var links = new LinkedHashMap<String, Limits>();
    var points = new LinkedHashMap<String, Viewpoint>();
    for (var e : g.elements())
      if (e.profile() != null || !e.attributes().isEmpty())
        nodes.put(e.id(), new Details(e.profile(), e.attributes()));
    for (var r : g.relationships())
      if (r.sourceMultiplicity() != null || r.targetMultiplicity() != null)
        links.put(r.id(), new Limits(r.sourceMultiplicity(), r.targetMultiplicity()));
    for (var p : g.viewpoints())
      try {
        ExchangeViews.checkPoint(p);
      } catch (IOException ex) {
        points.put(p.id(), p);
      }
    return new AmeffMetadata(g.profiles(), g.impacts(), nodes, links, points);
  }

  boolean empty() {
    return profiles.isEmpty()
        && impacts.isEmpty()
        && elements.isEmpty()
        && relationships.isEmpty()
        && viewpoints.isEmpty();
  }

  void write(XMLStreamWriter w, String id) throws Exception {
    w.writeStartElement("properties");
    w.writeStartElement("property");
    w.writeAttribute("propertyDefinitionRef", id);
    field(w, "value", JSON.writeValueAsString(this));
    w.writeEndElement();
    w.writeEndElement();
  }

  static void definition(XMLStreamWriter w, String id) throws Exception {
    w.writeStartElement("propertyDefinitions");
    w.writeStartElement("propertyDefinition");
    w.writeAttribute("identifier", id);
    w.writeAttribute("type", "string");
    field(w, "name", NAME);
    w.writeEndElement();
    w.writeEndElement();
  }

  private static Element only(Element parent, String tag) throws IOException {
    if (parent == null) throw new IOException("Missing property section");
    var items = children(parent);
    if (items.size() != 1 || !tag.equals(items.getFirst().getLocalName()))
      throw new IOException("Expected one " + tag);
    return items.getFirst();
  }

  static AmeffMetadata read(Element props, Element definitions, Set<String> ids)
      throws IOException {
    var p = only(props, "property");
    attributes(p, "propertyDefinitionRef");
    var def = only(definitions, "propertyDefinition");
    attributes(def, "identifier", "type");
    String id = def.getAttribute("identifier");
    identifier(id, ids);
    if (!id.equals(p.getAttribute("propertyDefinitionRef"))
        || !"string".equals(def.getAttribute("type"))
        || !NAME.equals(scalar(only(def, "name"))))
      throw new IOException("Unsupported model property");
    var data = JSON.readValue(scalar(only(p, "value")), AmeffMetadata.class);
    if (data == null
        || data.profiles == null
        || data.impacts == null
        || data.elements == null
        || data.relationships == null
        || data.viewpoints == null) throw new IOException("Incomplete ArchContext property");
    return data;
  }

  Architecture restore(Architecture g) throws IOException {
    var nodes = new ArrayList<WorkspaceFormatService.Element>();
    var links = new ArrayList<Relationship>();
    var points = new ArrayList<Viewpoint>();
    var extra = new HashMap<>(elements);
    var limits = new HashMap<>(relationships);
    var fallback = new HashMap<>(viewpoints);
    for (var e : g.elements()) {
      var d = extra.remove(e.id());
      nodes.add(
          new WorkspaceFormatService.Element(
              e.id(),
              AmeffCompatibility.nativeType(e.type()),
              e.name(),
              e.documentation(),
              d == null ? null : d.profile(),
              d == null ? Map.of() : d.attributes()));
    }
    for (var r : g.relationships()) {
      var mult = limits.remove(r.id());
      links.add(
          mult == null
              ? r
              : new Relationship(
                  r.id(), r.type(), r.source(), r.target(), mult.source(), mult.target()));
    }
    for (var p : g.viewpoints()) {
      var original = fallback.remove(p.id());
      if (original != null) {
        if (!AmeffCompatibility.project(original).equals(p))
          throw new IOException("Conflicting viewpoint metadata: " + p.id());
        points.add(original);
        continue;
      }
      ExchangeViews.checkPoint(p);
      var selectors = new LinkedHashSet<String>();
      for (String type : p.elementTypes()) selectors.add(AmeffCompatibility.nativeType(type));
      points.add(
          new Viewpoint(
              p.id(),
              p.name(),
              p.stakeholders(),
              p.concerns(),
              List.copyOf(selectors),
              p.relationshipTypes(),
              p.stakeholdersByConcern(),
              p.purposes(),
              p.content()));
    }
    if (!extra.isEmpty() || !limits.isEmpty() || !fallback.isEmpty())
      throw new IOException("Orphan ArchContext metadata");
    return new Architecture(nodes, links, points, g.views(), List.of(), profiles, impacts);
  }
}
