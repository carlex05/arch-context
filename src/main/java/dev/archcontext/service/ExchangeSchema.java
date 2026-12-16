package dev.archcontext.service;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import javax.xml.XMLConstants;
import javax.xml.transform.dom.DOMSource;
import javax.xml.validation.SchemaFactory;
import org.w3c.dom.Document;
import org.w3c.dom.ls.DOMImplementationLS;

/** Compile the local 3.1 diagram schema and its dependencies without following remote URLs. */
final class ExchangeSchema {
  private ExchangeSchema() {}

  static void validate(Document document, Path dir) throws Exception {
    var factory=SchemaFactory.newInstance(XMLConstants.W3C_XML_SCHEMA_NS_URI);
    factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING,true);
    factory.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD,"");
    factory.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
    var dom=(DOMImplementationLS)document.getImplementation().getFeature("LS","3.0");
    Map<String,byte[]> files=new HashMap<>();
    for (String name : List.of("archimate3_Model.xsd","archimate3_View.xsd","xml.xsd"))
      files.put(name,Files.readAllBytes(dir.resolve(name)));
    factory.setResourceResolver((type,namespace,publicId,systemId,base)->{
      String name="http://www.w3.org/2001/xml.xsd".equals(systemId) ? "xml.xsd" : systemId;
      byte[] bytes=files.get(name);
      if (bytes==null) throw new IllegalArgumentException("Unexpected schema dependency: "+systemId);
      var input=dom.createLSInput();
      input.setSystemId(dir.resolve(name).toUri().toString());
      input.setByteStream(new ByteArrayInputStream(bytes));
      return input;
    });
    var validator=factory.newSchema(dir.resolve("archimate3_Diagram.xsd").toFile()).newValidator();
    validator.setProperty(XMLConstants.ACCESS_EXTERNAL_DTD,"");
    validator.setProperty(XMLConstants.ACCESS_EXTERNAL_SCHEMA,"");
    validator.validate(new DOMSource(document));
  }
}
