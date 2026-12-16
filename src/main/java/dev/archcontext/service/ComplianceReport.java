package dev.archcontext.service;

import java.io.IOException;
import java.nio.file.Path;
import java.util.*;

/** Report implemented checks separately from unverified normative obligations. */
public final class ComplianceReport {
  public record Check(String reference,String scope,String status) {}
  public record Report(String standard,String version,boolean workspaceValid,boolean conformanceVerified,
      List<String> errors,Map<String,Integer> combinations,List<Check> checks) {}

  public Report inspect(Path root) {
    List<String> errors = new ArrayList<>();
    try {
      var manifest=new WorkspaceFormatService().read(root);
      new ArchitectureContextService().validate(root,manifest);
    } catch (IOException | RuntimeException e) {
      errors.add(e.getMessage()==null ? e.getClass().getSimpleName() : e.getMessage());
    }
    Map<String,Integer> counts = new TreeMap<>();
    var types=Metamodel.TYPES.values().stream().filter(t -> t.aspect()!=Metamodel.Aspect.CONNECTOR).toList();
    for (var from : types) for (var to : types) for (String kind : Metamodel.LINKS) {
      String status=ArchitectureRules.allowed(from.name(),kind,to.name(),true) ? "direct"
          : ArchitectureRules.allowed(from.name(),kind,to.name(),false) ? "derivedOnly" : "forbidden";
      counts.merge(status,1,Integer::sum);
    }
    return new Report("ArchiMate","4",errors.isEmpty(),false,errors,counts,List.of(
        new Check("3-12","Typed vocabulary and cross-domain checks","partial"),
        new Check("B.5","42 x 42 element grid","reviewed against evaluation copy, regression digest in tests"),
        new Check("5, B","Junctions, relationship endpoints and additional restrictions","partial"),
        new Check("B","Bounded inference with evidence","partial"),
        new Check("13","Semantic views and viewpoints","partial"),
        new Check("14","Element profiles and typed attributes","partial"),
        new Check("A","Standard graphical notation","pending"),
        new Check("C19C","Shared AMEFF 3.1 XML subset","partial")));
  }
}
