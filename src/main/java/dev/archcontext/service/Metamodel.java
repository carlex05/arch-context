package dev.archcontext.service;

import java.util.*;

/** ArchContext identifiers for the ArchiMate 4 profile. Classification follows Linked.Archi 4. */
public final class Metamodel {
  private Metamodel() {}

  public enum Domain { MOTIVATION, STRATEGY, COMMON, BUSINESS, APPLICATION, TECHNOLOGY,
                       IMPLEMENTATION_MIGRATION, CROSS_DOMAIN }
  public enum Aspect { MOTIVATION, STRUCTURE, ACTIVE, PASSIVE, BEHAVIOR, COMPOSITE, CONNECTOR }
  public enum Link { Composition, Aggregation, Assignment, Realization, Serving, Access,
                     Influence, Association, Triggering, Flow, Specialization }
  public record Type(String name, Domain domain, Aspect aspect) {}
  public static final Map<String, Type> TYPES;
  public static final Set<String> LINKS;
  static {
    Map<String,Type> types = new LinkedHashMap<>();
    register(types, Domain.MOTIVATION, Aspect.MOTIVATION,
        "Stakeholder Driver Assessment Goal Outcome Principle Requirement Meaning Value");
    register(types, Domain.STRATEGY, Aspect.STRUCTURE, "Resource");
    register(types, Domain.STRATEGY, Aspect.BEHAVIOR, "Capability ValueStream CourseOfAction");
    register(types, Domain.COMMON, Aspect.ACTIVE, "Role Path Collaboration");
    register(types, Domain.COMMON, Aspect.BEHAVIOR, "Process Function Service Event");
    register(types, Domain.BUSINESS, Aspect.ACTIVE, "BusinessActor BusinessInterface");
    register(types, Domain.BUSINESS, Aspect.PASSIVE, "BusinessObject");
    register(types, Domain.BUSINESS, Aspect.COMPOSITE, "Product");
    register(types, Domain.APPLICATION, Aspect.ACTIVE, "ApplicationComponent ApplicationInterface");
    register(types, Domain.APPLICATION, Aspect.PASSIVE, "DataObject");
    register(types, Domain.TECHNOLOGY, Aspect.ACTIVE,
        "Node Device SystemSoftware TechnologyInterface CommunicationNetwork Equipment Facility DistributionNetwork");
    register(types, Domain.TECHNOLOGY, Aspect.PASSIVE, "Artifact Material");
    register(types, Domain.IMPLEMENTATION_MIGRATION, Aspect.PASSIVE, "Deliverable");
    register(types, Domain.IMPLEMENTATION_MIGRATION, Aspect.BEHAVIOR, "WorkPackage");
    register(types, Domain.IMPLEMENTATION_MIGRATION, Aspect.COMPOSITE, "Plateau");
    register(types, Domain.CROSS_DOMAIN, Aspect.COMPOSITE, "Grouping Location");
    register(types, Domain.CROSS_DOMAIN, Aspect.CONNECTOR, "AndJunction OrJunction");
    TYPES = Collections.unmodifiableMap(types);
    Set<String> links = new LinkedHashSet<>();
    for (Link link : Link.values()) links.add(link.name());
    LINKS = Collections.unmodifiableSet(links);
  }

  private static void register(Map<String, Type> types, Domain domain, Aspect aspect, String names) {
    for (String name : names.split(" "))
      if (types.putIfAbsent(name, new Type(name,domain,aspect)) != null)
        throw new IllegalStateException("Duplicate metamodel type: " + name);
  }

  public static Map<String,Object> describe() {
    return Map.of("version",WorkspaceFormatService.METAMODEL_VERSION,
        "elements",TYPES.values(),"relationships",LINKS);
  }
}
