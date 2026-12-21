package dev.archcontext.domain;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class Models {
  private Models() {}

  public record ArchContextWorkspace(Path root, Path archContextDir) {}

  public record Solution(
      String id,
      String name,
      String description,
      String vision,
      List<CrossCuttingConcern> crossCuttingConcerns,
      List<GlossaryTerm> glossary) {
    public Solution {
      crossCuttingConcerns = crossCuttingConcerns == null ? List.of() : crossCuttingConcerns;
      glossary = glossary == null ? List.of() : glossary;
    }

    public Solution(String id, String name, String description) {
      this(id, name, description, null, List.of(), List.of());
    }
  }

  public record CrossCuttingConcern(String id, String title, String description) {}

  public record GlossaryTerm(
      String term, String definition, List<String> aliases, List<String> relatedTerms) {
    public GlossaryTerm {
      aliases = aliases == null ? List.of() : aliases;
      relatedTerms = relatedTerms == null ? List.of() : relatedTerms;
    }

    public GlossaryTerm(String term, String definition) {
      this(term, definition, List.of(), List.of());
    }
  }

  public record Principle(
      String id, String title, String description, String rationale, List<String> appliesTo) {
    public Principle {
      appliesTo = appliesTo == null ? List.of() : appliesTo;
    }

    public Principle(String id, String title, String description) {
      this(id, title, description, null, List.of());
    }
  }

  public record RepositoryDefinition(
      String id,
      String name,
      String path,
      String type,
      String language,
      String boundedContext,
      String description,
      List<Responsibility> responsibilities,
      List<Component> components) {
    public RepositoryDefinition {
      responsibilities = responsibilities == null ? List.of() : responsibilities;
      components = components == null ? List.of() : components;
    }

    public RepositoryDefinition(
        String id,
        String name,
        String path,
        String type,
        String language,
        String boundedContext,
        String description) {
      this(id, name, path, type, language, boundedContext, description, List.of(), List.of());
    }
  }

  public record Responsibility(String id, String description, String category) {
    public Responsibility(String id, String description) {
      this(id, description, null);
    }
  }

  public record Component(
      String id,
      String name,
      String type,
      String path,
      String description,
      List<String> responsibilities,
      List<String> dependsOn,
      String archimateType) {
    public Component(String id,String name,String type,String path,String description,
                     List<String> responsibilities,List<String> dependsOn) {
      this(id,name,type,path,description,responsibilities,dependsOn,null);
    }

    public Component {
      responsibilities = responsibilities == null ? List.of() : responsibilities;
      dependsOn = dependsOn == null ? List.of() : dependsOn;
    }

    public Component(
        String id, String name, String type, String description, List<String> responsibilities) {
      this(id, name, type, null, description, responsibilities, List.of());
    }
  }

  public record ComponentRef(
      String repositoryId,
      String componentId,
      String path,
      Integer lineStart,
      Integer lineEnd,
      String role,
      String note) {
    public ComponentRef(String repositoryId, String componentId) {
      this(repositoryId, componentId, null, null, null, null, null);
    }
  }

  public record LocalRepositoryOverride(String path) {}

  public record Requirement(
      String id,
      String description,
      String status,
      String obsoleteReason,
      String supersededBy,
      String relatedAdr) {
    public Requirement(String id, String description) {
      this(id, description, null, null, null, null);
    }

    public boolean implementable() {
      String normalized = status == null || status.isBlank() ? "active" : status;
      return "active".equalsIgnoreCase(normalized);
    }
  }

  public record AcceptanceCriterion(
      String id,
      String description,
      String status,
      String obsoleteReason,
      String supersededBy,
      String relatedAdr) {
    public AcceptanceCriterion(String id, String description) {
      this(id, description, null, null, null, null);
    }

    public boolean implementable() {
      String normalized = status == null || status.isBlank() ? "active" : status;
      return "active".equalsIgnoreCase(normalized);
    }
  }

  public record Constraint(
      String id,
      String title,
      String description,
      String status,
      String obsoleteReason,
      String supersededBy,
      String relatedAdr) {
    public Constraint(String id, String title, String description) {
      this(id, title, description, null, null, null, null);
    }

    public boolean implementable() {
      String normalized = status == null || status.isBlank() ? "active" : status;
      return "active".equalsIgnoreCase(normalized);
    }
  }

  public record OutOfScopeItem(String description) {}

  public record OpenQuestion(String id, String question) {}

  public record SpecMetadata(
      String priority, Double effortHours, String sprint, String phase, List<String> tags) {
    public SpecMetadata {
      tags = tags == null ? List.of() : tags;
    }
  }

  public record RepositoryChange(
      String repositoryId,
      String role,
      String summary,
      List<String> requirements,
      List<String> acceptanceCriteria,
      List<String> contractsProvided,
      List<String> contractsConsumed,
      List<String> outOfScope) {
    public RepositoryChange {
      requirements = requirements == null ? List.of() : requirements;
      acceptanceCriteria = acceptanceCriteria == null ? List.of() : acceptanceCriteria;
      contractsProvided = contractsProvided == null ? List.of() : contractsProvided;
      contractsConsumed = contractsConsumed == null ? List.of() : contractsConsumed;
      outOfScope = outOfScope == null ? List.of() : outOfScope;
    }
  }

  public record ChangeLogEntry(
      String id, String date, String summary, String reason, String relatedAdr, String changedBy) {}

  public record SpecRelation(String specId, String type, String status, String note) {
    public boolean active() {
      return status == null || status.isBlank() || "active".equalsIgnoreCase(status);
    }
  }

  public record AdrRelation(String adrId, String type, String status, String note) {
    public boolean active() {
      return status == null || status.isBlank() || "active".equalsIgnoreCase(status);
    }
  }

  public record Spec(
      String id,
      String title,
      String status,
      String owner,
      String problem,
      String businessGoal,
      List<String> affectedRepositories,
      List<String> affectedBoundedContexts,
      List<Requirement> functionalRequirements,
      List<Requirement> nonFunctionalRequirements,
      List<AcceptanceCriterion> acceptanceCriteria,
      List<String> constraints,
      List<Constraint> structuredConstraints,
      List<ComponentRef> affectedComponents,
      List<OutOfScopeItem> outOfScope,
      List<OpenQuestion> openQuestions,
      List<RepositoryChange> repositoryChanges,
      SpecMetadata metadata,
      List<ChangeLogEntry> changeLog,
      String supersededBy,
      List<String> supersedes,
      String statusNote,
      List<SpecRelation> relatedSpecs,
      List<AdrRelation> relatedAdrLinks,
      List<String> relatedAdrs,
      String sourcePath) {
    public Spec {
      affectedRepositories = affectedRepositories == null ? List.of() : affectedRepositories;
      affectedBoundedContexts =
          affectedBoundedContexts == null ? List.of() : affectedBoundedContexts;
      functionalRequirements = functionalRequirements == null ? List.of() : functionalRequirements;
      nonFunctionalRequirements =
          nonFunctionalRequirements == null ? List.of() : nonFunctionalRequirements;
      acceptanceCriteria = acceptanceCriteria == null ? List.of() : acceptanceCriteria;
      constraints = constraints == null ? List.of() : constraints;
      structuredConstraints = structuredConstraints == null ? List.of() : structuredConstraints;
      affectedComponents = affectedComponents == null ? List.of() : affectedComponents;
      outOfScope = outOfScope == null ? List.of() : outOfScope;
      openQuestions = openQuestions == null ? List.of() : openQuestions;
      repositoryChanges = repositoryChanges == null ? List.of() : repositoryChanges;
      changeLog = changeLog == null ? List.of() : changeLog;
      supersedes = supersedes == null ? List.of() : supersedes;
      relatedSpecs = relatedSpecs == null ? List.of() : relatedSpecs;
      relatedAdrLinks = relatedAdrLinks == null ? List.of() : relatedAdrLinks;
      relatedAdrs = relatedAdrs == null ? List.of() : relatedAdrs;
    }

    public Spec(
        String id,
        String title,
        String status,
        String owner,
        String problem,
        String businessGoal,
        List<String> affectedRepositories,
        List<String> affectedBoundedContexts,
        List<Requirement> functionalRequirements,
        List<Requirement> nonFunctionalRequirements,
        List<AcceptanceCriterion> acceptanceCriteria,
        List<String> constraints,
        List<Constraint> structuredConstraints,
        List<ComponentRef> affectedComponents,
        List<OutOfScopeItem> outOfScope,
        List<OpenQuestion> openQuestions,
        List<String> relatedAdrs,
        String sourcePath) {
      this(
          id,
          title,
          status,
          owner,
          problem,
          businessGoal,
          affectedRepositories,
          affectedBoundedContexts,
          functionalRequirements,
          nonFunctionalRequirements,
          acceptanceCriteria,
          constraints,
          structuredConstraints,
          affectedComponents,
          outOfScope,
          openQuestions,
          List.of(),
          null,
          List.of(),
          null,
          List.of(),
          null,
          List.of(),
          List.of(),
          relatedAdrs,
          sourcePath);
    }

    public Spec(
        String id,
        String title,
        String status,
        String owner,
        String problem,
        String businessGoal,
        List<String> affectedRepositories,
        List<String> affectedBoundedContexts,
        List<Requirement> functionalRequirements,
        List<Requirement> nonFunctionalRequirements,
        List<AcceptanceCriterion> acceptanceCriteria,
        List<String> constraints,
        List<String> relatedAdrs,
        String sourcePath) {
      this(
          id,
          title,
          status,
          owner,
          problem,
          businessGoal,
          affectedRepositories,
          affectedBoundedContexts,
          functionalRequirements,
          nonFunctionalRequirements,
          acceptanceCriteria,
          constraints,
          List.of(),
          List.of(),
          List.of(),
          List.of(),
          List.of(),
          null,
          List.of(),
          null,
          List.of(),
          null,
          List.of(),
          List.of(),
          relatedAdrs,
          sourcePath);
    }
  }

  public record Adr(
      String id,
      String title,
      String status,
      String date,
      String context,
      String decision,
      String supersededBy,
      String statusNote,
      List<String> consequences,
      List<String> affectedRepositories,
      List<String> relatedSpecs,
      List<ChangeLogEntry> changeLog,
      List<String> supersedes,
      String sourcePath) {
    public Adr {
      changeLog = changeLog == null ? List.of() : changeLog;
      supersedes = supersedes == null ? List.of() : supersedes;
    }

    public Adr(
        String id,
        String title,
        String status,
        String date,
        String context,
        String decision,
        List<String> consequences,
        List<String> affectedRepositories,
        List<String> relatedSpecs,
        String sourcePath) {
      this(
          id,
          title,
          status,
          date,
          context,
          decision,
          null,
          null,
          consequences,
          affectedRepositories,
          relatedSpecs,
          List.of(),
          List.of(),
          sourcePath);
    }
  }

  public record ReviewEvidence(
      String path, Integer lineStart, Integer lineEnd, String note) {}

  public record ProposedReviewAction(
      String id,
      String type,
      String status,
      String targetId,
      String title,
      String description) {}

  public record FindingResolution(
      String summary,
      String resolvedDate,
      String resolvedBy,
      String relatedAdr,
      String relatedConstraint) {}

  public record ReviewFinding(
      String id,
      String type,
      String severity,
      String category,
      String status,
      String title,
      String description,
      List<ReviewEvidence> evidence,
      List<String> relatedRequirements,
      List<String> relatedAcceptanceCriteria,
      List<String> relatedConstraints,
      List<String> relatedAdrs,
      String recommendation,
      List<ProposedReviewAction> proposedActions,
      FindingResolution resolution) {
    public ReviewFinding {
      evidence = evidence == null ? List.of() : evidence;
      relatedRequirements = relatedRequirements == null ? List.of() : relatedRequirements;
      relatedAcceptanceCriteria =
          relatedAcceptanceCriteria == null ? List.of() : relatedAcceptanceCriteria;
      relatedConstraints = relatedConstraints == null ? List.of() : relatedConstraints;
      relatedAdrs = relatedAdrs == null ? List.of() : relatedAdrs;
      proposedActions = proposedActions == null ? List.of() : proposedActions;
    }

    public boolean actionable() {
      return !Set.of("resolved", "wont-fix", "dismissed")
          .contains(String.valueOf(status).toLowerCase(java.util.Locale.ROOT));
    }
  }

  public record ImplementationReview(
      String id,
      String specId,
      String repositoryId,
      String branch,
      String commit,
      String reviewer,
      String reviewDate,
      String status,
      String summary,
      String statusNote,
      List<ReviewFinding> findings,
      String sourcePath) {
    public ImplementationReview {
      findings = findings == null ? List.of() : findings;
    }
  }

  public record ImplementationReviewSummary(
      String id,
      String specId,
      String repositoryId,
      String branch,
      String commit,
      String reviewer,
      String reviewDate,
      String status,
      String summary,
      long actionableFindings,
      int totalFindings) {}

  public record Guideline(
      String id,
      String title,
      String category,
      AppliesTo appliesTo,
      List<GuidelineRule> rules,
      List<String> references,
      List<String> relatedAdrs,
      List<String> relatedSpecs,
      String sourcePath) {
    public Guideline {
      rules = rules == null ? List.of() : rules;
      references = references == null ? List.of() : references;
      relatedAdrs = relatedAdrs == null ? List.of() : relatedAdrs;
      relatedSpecs = relatedSpecs == null ? List.of() : relatedSpecs;
    }

    public Guideline(
        String id, String title, AppliesTo appliesTo, List<GuidelineRule> rules, String sourcePath) {
      this(id, title, null, appliesTo, rules, List.of(), List.of(), List.of(), sourcePath);
    }
  }

  public record AppliesTo(
      List<String> repositoryIds, List<String> languages, List<String> repositoryTypes) {
    public AppliesTo {
      repositoryIds = repositoryIds == null ? List.of() : repositoryIds;
      languages = languages == null ? List.of() : languages;
      repositoryTypes = repositoryTypes == null ? List.of() : repositoryTypes;
    }

    public AppliesTo(List<String> languages, List<String> repositoryTypes) {
      this(List.of(), languages, repositoryTypes);
    }
  }

  public record RuleApplicability(String scope,String enforcement,List<String> specificationIds,
      List<String> requirementIds,List<String> repositoryIds,List<String> repositoryTypes,
      List<String> languages,List<String> technologies) {
    public RuleApplicability {
      scope=Objects.requireNonNullElse(scope,"inherit");
      enforcement=Objects.requireNonNullElse(enforcement,"mandatory");
      specificationIds=copy(specificationIds);
      requirementIds=copy(requirementIds);
      repositoryIds=copy(repositoryIds);
      repositoryTypes=copy(repositoryTypes);
      languages=copy(languages);
      technologies=copy(technologies);
      if (!Set.of("inherit","global","specification","requirement","technology","repository").contains(scope)
          || !Set.of("mandatory","advisory").contains(enforcement)
          || scope.equals("specification") && specificationIds.isEmpty()
          || scope.equals("requirement") && requirementIds.isEmpty()
          || scope.equals("technology") && technologies.isEmpty()
          || scope.equals("repository") && repositoryIds.isEmpty() && repositoryTypes.isEmpty() && languages.isEmpty())
        throw new IllegalArgumentException("Invalid guideline rule applicability");
    }
    private static List<String> copy(List<String> labels) {
      return labels==null?List.of():List.copyOf(labels);
    }
  }

  public record GuidelineRule(
      String id, String description, String statement, String rationale, RuleExamples examples, RuleApplicability applicability) {
    public GuidelineRule(String id,String description,String statement,String rationale,RuleExamples examples) {
      this(id,description,statement,rationale,examples,null);
    }
    public GuidelineRule(String id, String description) {
      this(id, description, null, null, null);
    }
  }

  public record RuleExamples(List<String> good, List<String> bad) {
    public RuleExamples {
      good = good == null ? List.of() : good;
      bad = bad == null ? List.of() : bad;
    }
  }

  public record ContextDocument(
      String type, String id, String title, String path, String content, String hash) {}

  public record DocumentChunk(
      long documentId,
      String documentType,
      String documentKey,
      String title,
      String path,
      String content,
      double score) {}

  public record RepositoryContext(
      RepositoryDefinition repository,
      List<Spec> specs,
      List<Adr> adrs,
      List<Guideline> guidelines,
      List<String> constraints) {}

  public record SpecSummary(
      String id,
      String title,
      String status,
      String owner,
      String problem,
      String businessGoal,
      List<String> affectedRepositories,
      List<String> relatedAdrs,
      String sourcePath) {}

  public record SolutionContext(
      Solution solution,
      List<Principle> principles,
      List<RepositoryDefinition> repositories,
      List<SpecSummary> activeSpecs,
      List<Adr> acceptedAdrs) {}

  public record ValidationResult(
      List<String> missingSections, List<String> warnings, List<String> suggestions) {}

  public record WriteValidation(List<String> errors, List<String> warnings) {}

  public record WriteResult(
      boolean changed,
      boolean dryRun,
      List<String> updatedFiles,
      String summary,
      WriteValidation validation,
      Object object) {}

  public record ImplementationContext(
      SpecSummary spec,
      List<RepositoryDefinition> affectedRepositories,
      RepositoryContext repositoryContext,
      List<Requirement> functionalRequirements,
      List<Requirement> nonFunctionalRequirements,
      List<AcceptanceCriterion> acceptanceCriteria,
      List<String> constraints,
      List<Constraint> structuredConstraints,
      List<ChangeLogEntry> recentChanges,
      List<Adr> relatedAdrs,
      List<Guideline> applicableGuidelines) {}

  public record RepositoryImplementationContext(
      SpecSummary spec,
      RepositoryDefinition repository,
      RepositoryChange repositoryChange,
      List<RepositoryDefinition> otherAffectedRepositories,
      List<Requirement> applicableFunctionalRequirements,
      List<Requirement> applicableNonFunctionalRequirements,
      List<AcceptanceCriterion> applicableAcceptanceCriteria,
      List<String> constraints,
      List<Constraint> structuredConstraints,
      List<ChangeLogEntry> recentChanges,
      List<Adr> relatedAdrs,
      List<Guideline> applicableGuidelines) {}

  public record AgentBriefing(
      Solution solution,
      List<Principle> principles,
      List<GlossaryTerm> glossary,
      SpecSummary spec,
      RepositoryDefinition repository,
      RepositoryChange repositoryChange,
      List<RepositoryDefinition> otherAffectedRepositories,
      List<ComponentRef> affectedComponents,
      List<Requirement> functionalRequirements,
      List<Requirement> nonFunctionalRequirements,
      List<AcceptanceCriterion> acceptanceCriteria,
      List<String> constraints,
      List<Constraint> structuredConstraints,
      List<ChangeLogEntry> recentChanges,
      List<Adr> relatedAdrs,
      List<Guideline> applicableGuidelines) {}

  public record DeveloperReviewBriefing(
      SpecSummary spec,
      RepositoryDefinition repository,
      RepositoryChange repositoryChange,
      ImplementationReview review,
      List<Constraint> activeConstraints,
      List<Adr> relatedAdrs,
      List<Guideline> applicableGuidelines) {}

  public record PromptTemplate(
      String name, String description, List<String> arguments, String template) {}

  public record McpRequest(String jsonrpc, Object id, String method, Map<String, Object> params) {}
}
