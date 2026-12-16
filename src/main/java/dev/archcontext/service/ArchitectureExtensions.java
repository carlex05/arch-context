package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;
import java.io.IOException;
import java.time.*;
import java.util.*;

final class ArchitectureExtensions {
  private ArchitectureExtensions() {}
  private static boolean present(String value) { return value!=null && !value.isBlank(); }
  static void validate(Architecture graph, List<Element> nodes) throws IOException {
    Map<String,Profile> profiles=new HashMap<>();
    Map<String,String> types=new HashMap<>();
    for (Profile p : graph.profiles()) {
      if (p==null || !present(p.id()) || !Metamodel.TYPES.containsKey(p.baseType())
          || Metamodel.TYPES.containsKey(p.id()) || profiles.put(p.id(),p)!=null || p.attributes()==null)
        throw new IOException("Invalid or duplicate profile: "+p);
      for (var field : p.attributes().entrySet())
        if (!present(field.getKey()) || !present(field.getValue())
            || !Set.of("string","number","boolean").contains(field.getValue()))
          throw new IOException("Unknown attribute definition in "+p.id());
    }
    for (var e : nodes) {
      types.put(e.id(),e.type());
      if (e.profile()==null && e.attributes().isEmpty()) continue;
      Profile p=profiles.get(e.profile());
      if (p==null || !e.type().equals(p.baseType())) throw new IOException("Profile mismatch: "+e.id());
      for (var field : e.attributes().entrySet()) {
        Object value=field.getValue();
        String kind=p.attributes().get(field.getKey());
        if (!("string".equals(kind) && value instanceof String
            || "number".equals(kind) && value instanceof Number
            || "boolean".equals(kind) && value instanceof Boolean))
          throw new IOException("Invalid attribute "+field.getKey()+" on "+e.id());
      }
    }
    Set<String> ids=new HashSet<>();
    for (Impact i : graph.impacts()) {
      if (i==null || !present(i.id()) || !ids.add(i.id())
          || !"Goal".equals(types.get(i.goalId())) || !"Requirement".equals(types.get(i.requirementId()))
          || !present(i.metric()) || !present(i.unit()) || i.baseline()==null || i.target()==null
          || i.observations()==null || (i.specId()!=null && !present(i.specId()))
          || (i.implementation()!=null && !present(i.implementation())))
        throw new IOException("Invalid business impact: "+i);
      LocalDate last=null;
      for (var item : i.observations()) {
        if (item==null || !present(item.date()) || item.value()==null || !present(item.evidence()))
          throw new IOException("Missing observation or evidence: "+i.id());
        try {
          LocalDate date=LocalDate.parse(item.date());
          if (last!=null && !date.isAfter(last)) throw new IOException("Observation dates must increase: "+i.id());
          last=date;
        } catch (DateTimeException ex) { throw new IOException("Invalid impact date: "+i.id(),ex); }
      }
    }
  }
}
