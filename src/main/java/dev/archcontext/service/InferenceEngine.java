package dev.archcontext.service;

import dev.archcontext.service.ArchitectureContextService.Context;
import dev.archcontext.service.ArchitectureRules.Inference;
import dev.archcontext.service.WorkspaceFormatService.Relationship;
import java.util.*;

/** A bounded fixed point over proven facts. Never chain a potential result. */
final class InferenceEngine {
  private InferenceEngine() {}
  record Key(String from,String kind,String to) {}
  static List<Inference> derive(Context view, int maxDepth, boolean includePotential) {
    if (maxDepth<2 || maxDepth>32) throw new IllegalArgumentException("maxDepth must be 2..32");
    Map<Key,Relationship> facts=new LinkedHashMap<>();
    Map<String,List<String>> proofs=new HashMap<>();
    Map<Key,Inference> proven=new LinkedHashMap<>(), candidates=new LinkedHashMap<>();
    for (Relationship edge : view.relationships()) {
      facts.putIfAbsent(new Key(edge.source(),edge.type(),edge.target()),edge);
      proofs.put(edge.id(),List.of(edge.id()));
    }
    int sequence=0;
    for (int depth=2; depth<=maxDepth; depth++) {
      if (facts.size()>5000) throw new IllegalArgumentException("Narrow the view: inference limit exceeded");
      Context current=new Context(view.metamodelVersion(),view.elements(),List.copyOf(facts.values()),view.provenance());
      boolean changed=false;
      for (Inference rule : ArchitectureRules.derive(current)) {
        Key key=new Key(rule.source(),rule.type(),rule.target());
        if (facts.containsKey(key) || (rule.potential() && !includePotential)) continue;
        var evidence=new ArrayList<String>();
        for (String id : rule.evidence()) evidence.addAll(proofs.get(id));
        if (evidence.size()>depth || new HashSet<>(evidence).size()!=evidence.size()) continue;
        Inference expanded=new Inference(key.from(),key.kind(),key.to(),rule.rule(),
            rule.potential(),List.copyOf(evidence));
        if (rule.potential()) {
          candidates.putIfAbsent(key,expanded);
          continue;
        }
        candidates.remove(key);
        proven.put(key,expanded);
        String id;
        do { id="inferred-"+(++sequence); } while (proofs.containsKey(id));
        facts.put(key,new Relationship(id,key.kind(),key.from(),key.to()));
        proofs.put(id,expanded.evidence());
        changed=true;
      }
      if (!changed) break;
    }
    List<Inference> results=new ArrayList<>(proven.values());
    results.addAll(candidates.values());
    return List.copyOf(results);
  }
}
