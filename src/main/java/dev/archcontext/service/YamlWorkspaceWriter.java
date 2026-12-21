package dev.archcontext.service;

import dev.archcontext.domain.Models.*;
import dev.archcontext.yaml.*;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.*;

public class YamlWorkspaceWriter {
  private static final ExecutorService SPEC_INDEX_EXECUTOR =
      Executors.newSingleThreadExecutor(
          r -> {
            Thread thread = new Thread(r, "archcontext-spec-indexer");
            thread.setDaemon(true);
            return thread;
          });

  private final Path root;
  private final Path archContextDir;
  private final YamlMapper yaml = new YamlMapper();
  private final ImportService importService = new ImportService();
  private final WorkspaceValidator validator = new WorkspaceValidator();
  private ValidationCache validationCache;
  private volatile Future<?> pendingSpecIndexing = CompletableFuture.completedFuture(null);

  public YamlWorkspaceWriter(Path root) {
    this.root = root.toAbsolutePath().normalize();
    this.archContextDir = this.root.resolve(".archcontext");
  }

  public WriteResult upsertRepository(RepositoryDefinition repository, boolean dryRun) {
    Path target = repositoriesFile();
    validator.validateKnownWriteTarget(root, target);
    WriteValidation validation = validator.validateRepository(repository);
    if (!validation.errors().isEmpty()) {
      return result(false, dryRun, target, "Repository was not written.", validation, repository);
    }

    try {
      YamlDocuments doc = readOrNew(target);
      doc.schemaVersion = "1.1";
      if (doc.repositories == null) doc.repositories = new ArrayList<>();
      Optional<RepositoryDefinition> existing =
          doc.repositories.stream().filter(r -> r.id().equals(repository.id())).findFirst();
      boolean changed = existing.map(r -> !r.equals(repository)).orElse(true);
      doc.repositories.removeIf(r -> r.id().equals(repository.id()));
      doc.repositories.add(repository);
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      String action = existing.isPresent() ? "Updated repository " : "Created repository ";
      return result(
          changed, dryRun, target, action + repository.id() + ".", validation, repository);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "Repository was not written.",
          new WriteValidation(List.of(e.getMessage()), validation.warnings()),
          repository);
    }
  }

  public WriteResult upsertSolution(
      Solution solution, List<Principle> principles, boolean dryRun) {
    Path target = solutionFile();
    validator.validateKnownWriteTarget(root, target);
    WriteValidation validation = validator.validateSolution(solution, principles);
    if (!validation.errors().isEmpty()) {
      return result(false, dryRun, target, "Solution was not written.", validation, solution);
    }
    try {
      YamlDocuments doc = readOrNew(target);
      Solution existingSolution = doc.solution;
      List<Principle> safePrinciples = new ArrayList<>(nvl(principles));
      boolean changed = !Objects.equals(existingSolution, solution) || !nvl(doc.principles).equals(safePrinciples);
      doc.schemaVersion = "1.1";
      doc.solution = solution;
      doc.principles = safePrinciples;
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      return result(changed, dryRun, target, "Updated solution context.", validation, solution);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "Solution was not written.",
          new WriteValidation(List.of(e.getMessage()), validation.warnings()),
          solution);
    }
  }

  public WriteResult upsertSolutionPrinciple(Principle principle, boolean dryRun) {
    Path target = solutionFile();
    validator.validateKnownWriteTarget(root, target);
    try {
      YamlDocuments doc = readOrNew(target);
      if (doc.solution == null) {
        doc.solution = new Solution("archcontext-solution", "ArchContext Solution", null);
      }
      List<Principle> principles = new ArrayList<>(nvl(doc.principles));
      principles.removeIf(p -> p.id().equals(principle.id()));
      principles.add(principle);
      WriteValidation validation = validator.validateSolution(doc.solution, principles);
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, target, "Principle was not written.", validation, principle);
      }
      boolean changed = !nvl(doc.principles).equals(principles);
      doc.schemaVersion = "1.1";
      doc.principles = principles;
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      return result(changed, dryRun, target, "Upserted principle " + principle.id() + ".", validation, principle);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "Principle was not written.",
          new WriteValidation(List.of(e.getMessage()), List.of()),
          principle);
    }
  }

  public WriteResult upsertSolutionGlossaryTerm(GlossaryTerm term, boolean dryRun) {
    Path target = solutionFile();
    validator.validateKnownWriteTarget(root, target);
    try {
      YamlDocuments doc = readOrNew(target);
      Solution current =
          doc.solution == null
              ? new Solution("archcontext-solution", "ArchContext Solution", null)
              : doc.solution;
      List<GlossaryTerm> glossary = new ArrayList<>(nvl(current.glossary()));
      glossary.removeIf(t -> t.term().equalsIgnoreCase(term.term()));
      glossary.add(term);
      Solution updated =
          new Solution(
              current.id(),
              current.name(),
              current.description(),
              current.vision(),
              current.crossCuttingConcerns(),
              glossary);
      WriteValidation validation = validator.validateSolution(updated, doc.principles);
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, target, "Glossary term was not written.", validation, term);
      }
      boolean changed = !updated.equals(current);
      doc.schemaVersion = "1.1";
      doc.solution = updated;
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      return result(changed, dryRun, target, "Upserted glossary term " + term.term() + ".", validation, term);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "Glossary term was not written.",
          new WriteValidation(List.of(e.getMessage()), List.of()),
          term);
    }
  }

  public WriteResult mapRepositoryComponent(String repo,String id,String type,boolean dryRun) {
    try {
      var component=new RepositoryService().list(root).stream().filter(r->repo.equals(r.id()))
          .flatMap(r->r.components().stream()).filter(c->id.equals(c.id())).findFirst()
          .orElseThrow(()->new IllegalArgumentException("Unknown component: "+repo+"/"+id));
      return upsertRepositoryComponent(repo,new Component(id,component.name(),component.type(),
          component.path(),component.description(),component.responsibilities(),component.dependsOn(),type),dryRun);
    } catch (IOException e) { throw new IllegalArgumentException(e.getMessage(),e); }
  }

  public WriteResult upsertRepositoryComponent(
      String repositoryId, Component component, boolean dryRun) {
    return updateRepository(
        repositoryId,
        dryRun,
        "Repository component was not written.",
        repository -> {
          List<Component> components = new ArrayList<>(nvl(repository.components()));
          Component previous=components.stream().filter(c->c.id().equals(component.id())).findFirst().orElse(null);
          components.removeIf(c -> c.id().equals(component.id()));
          components.add(previous!=null && previous.archimateType()!=null && component.archimateType()==null
              ? new Component(component.id(),component.name(),component.type(),component.path(),
                  component.description(),component.responsibilities(),component.dependsOn(),previous.archimateType())
              : component);
          return new RepositoryDefinition(
              repository.id(),
              repository.name(),
              repository.path(),
              repository.type(),
              repository.language(),
              repository.boundedContext(),
              repository.description(),
              repository.responsibilities(),
              components);
        },
        "Upserted repository component " + component.id() + ".");
  }

  public WriteResult upsertRepositoryResponsibility(
      String repositoryId, Responsibility responsibility, boolean dryRun) {
    return updateRepository(
        repositoryId,
        dryRun,
        "Repository responsibility was not written.",
        repository -> {
          List<Responsibility> responsibilities = new ArrayList<>(nvl(repository.responsibilities()));
          responsibilities.removeIf(r -> r.id().equals(responsibility.id()));
          responsibilities.add(responsibility);
          return new RepositoryDefinition(
              repository.id(),
              repository.name(),
              repository.path(),
              repository.type(),
              repository.language(),
              repository.boundedContext(),
              repository.description(),
              responsibilities,
              repository.components());
        },
        "Upserted repository responsibility " + responsibility.id() + ".");
  }

  public WriteResult createSpec(Spec spec, boolean dryRun) {
    Path target = specFile(spec);
    validator.validateKnownWriteTarget(root, target);
    WriteValidation validation = validator.validateSpec(root, spec);
    if (Files.exists(target)) {
      validation =
          new WriteValidation(
              append(validation.errors(), "Spec already exists: " + relative(target)),
              validation.warnings());
    }
    if (!validation.errors().isEmpty()) {
      return result(false, dryRun, target, "Spec was not written.", validation, spec);
    }

    try {
      YamlDocuments doc = new YamlDocuments();
      doc.schemaVersion = "1.1";
      doc.spec = spec;
      if (!dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      return result(true, dryRun, target, "Created spec " + spec.id() + ".", validation, spec);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "Spec was not written.",
          new WriteValidation(List.of(e.getMessage()), validation.warnings()),
          spec);
    }
  }

  public WriteResult createAdr(Adr adr, boolean dryRun) {
    Path target = adrFile(adr);
    validator.validateKnownWriteTarget(root, target);
    WriteValidation validation = validator.validateAdr(root, adr);
    if (Files.exists(target)) {
      validation =
          new WriteValidation(
              append(validation.errors(), "ADR already exists: " + relative(target)),
              validation.warnings());
    }
    if (!validation.errors().isEmpty()) {
      return result(false, dryRun, target, "ADR was not written.", validation, adr);
    }

    try {
      YamlDocuments doc = new YamlDocuments();
      doc.schemaVersion = "1.1";
      doc.adr = adr;
      if (!dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      return result(true, dryRun, target, "Created ADR " + adr.id() + ".", validation, adr);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "ADR was not written.",
          new WriteValidation(List.of(e.getMessage()), validation.warnings()),
          adr);
    }
  }

  public WriteResult upsertAdr(Adr adr, boolean dryRun) {
    Path target = findAdrPath(adr.id());
    if (target == null) target = adrFile(adr);
    validator.validateKnownWriteTarget(root, target);
    WriteValidation validation = validator.validateAdr(root, adr);
    if (!validation.errors().isEmpty()) {
      return result(false, dryRun, target, "ADR was not written.", validation, adr);
    }

    try {
      YamlDocuments doc = Files.exists(target) ? yaml.read(target) : new YamlDocuments();
      Adr existing = doc.adr;
      boolean changed = existing == null || !existing.equals(adr);
      doc.schemaVersion = "1.1";
      doc.adr = adr;
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      String action = existing == null ? "Created ADR " : "Updated ADR ";
      return result(changed, dryRun, target, action + adr.id() + ".", validation, adr);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "ADR was not written.",
          new WriteValidation(List.of(e.getMessage()), validation.warnings()),
          adr);
    }
  }

  public WriteResult createGuideline(Guideline guideline, boolean dryRun) {
    Path target = guidelineFile(guideline.id());
    validator.validateKnownWriteTarget(root, target);
    WriteValidation validation = validator.validateGuideline(root, guideline);
    if (Files.exists(target)) {
      validation =
          new WriteValidation(
              append(validation.errors(), "Guideline already exists: " + relative(target)),
              validation.warnings());
    }
    if (!validation.errors().isEmpty()) {
      return result(false, dryRun, target, "Guideline was not written.", validation, guideline);
    }
    try {
      YamlDocuments doc = new YamlDocuments();
      doc.schemaVersion = "1.1";
      doc.guideline = guideline;
      if (!dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      return result(
          true, dryRun, target, "Created guideline " + guideline.id() + ".", validation, guideline);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "Guideline was not written.",
          new WriteValidation(List.of(e.getMessage()), validation.warnings()),
          guideline);
    }
  }

  public WriteResult upsertGuideline(Guideline guideline, boolean dryRun) {
    Path target = findGuidelinePath(guideline.id());
    if (target == null) target = guidelineFile(guideline.id());
    validator.validateKnownWriteTarget(root, target);
    WriteValidation validation = validator.validateGuideline(root, guideline);
    if (!validation.errors().isEmpty()) {
      return result(false, dryRun, target, "Guideline was not written.", validation, guideline);
    }
    try {
      YamlDocuments doc = Files.exists(target) ? yaml.read(target) : new YamlDocuments();
      Guideline existing = doc.guideline;
      boolean changed = existing == null || !existing.equals(guideline);
      doc.schemaVersion = "1.1";
      doc.guideline = guideline;
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      String action = existing == null ? "Created guideline " : "Updated guideline ";
      return result(changed, dryRun, target, action + guideline.id() + ".", validation, guideline);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "Guideline was not written.",
          new WriteValidation(List.of(e.getMessage()), validation.warnings()),
          guideline);
    }
  }

  public WriteResult createImplementationReview(ImplementationReview review, boolean dryRun) {
    Path target = reviewFile(review.id());
    validator.validateKnownWriteTarget(root, target);
    WriteValidation validation = validator.validateImplementationReview(root, review);
    ReviewFile existing = findImplementationReview(review.id());
    if (existing != null) {
      validation =
          new WriteValidation(
              append(validation.errors(), "Implementation review already exists: " + review.id()),
              validation.warnings());
    }
    if (!validation.errors().isEmpty()) {
      return result(
          false, dryRun, target, "Implementation review was not written.", validation, review);
    }
    try {
      YamlDocuments doc = new YamlDocuments();
      doc.schemaVersion = "1.1";
      doc.implementationReview = review;
      if (!dryRun) {
        writeAtomically(target, doc);
        reindexReview(target, review.id());
      }
      return result(
          true,
          dryRun,
          target,
          "Created implementation review " + review.id() + ".",
          validation,
          review);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          "Implementation review was not written.",
          new WriteValidation(List.of(e.getMessage()), validation.warnings()),
          review);
    }
  }

  public WriteResult upsertReviewFinding(
      String reviewId, ReviewFinding finding, boolean dryRun) {
    return updateImplementationReview(
        reviewId,
        dryRun,
        "Review finding was not written.",
        review -> {
          List<ReviewFinding> findings = new ArrayList<>(nvl(review.findings()));
          findings.removeIf(existing -> existing.id().equals(finding.id()));
          findings.add(finding);
          return implementationReview(review, review.status(), review.statusNote(), findings);
        },
        "Upserted review finding " + finding.id() + ".");
  }

  public WriteResult updateReviewFindingStatus(
      String reviewId,
      String findingId,
      String status,
      FindingResolution resolution,
      boolean dryRun) {
    return updateImplementationReview(
        reviewId,
        dryRun,
        "Review finding status was not updated.",
        review -> {
          List<ReviewFinding> findings = new ArrayList<>(nvl(review.findings()));
          ReviewFinding original =
              findings.stream()
                  .filter(finding -> findingId.equals(finding.id()))
                  .findFirst()
                  .orElseThrow(
                      () ->
                          new IllegalArgumentException(
                              "Unknown findingId in review " + reviewId + ": " + findingId));
          ReviewFinding updated =
              new ReviewFinding(
                  original.id(),
                  original.type(),
                  original.severity(),
                  original.category(),
                  status,
                  original.title(),
                  original.description(),
                  original.evidence(),
                  original.relatedRequirements(),
                  original.relatedAcceptanceCriteria(),
                  original.relatedConstraints(),
                  original.relatedAdrs(),
                  original.recommendation(),
                  original.proposedActions(),
                  resolution);
          findings.removeIf(finding -> findingId.equals(finding.id()));
          findings.add(updated);
          return implementationReview(review, review.status(), review.statusNote(), findings);
        },
        "Updated review finding " + findingId + " to " + status + ".");
  }

  public WriteResult updateImplementationReviewStatus(
      String reviewId, String status, String note, boolean dryRun) {
    return updateImplementationReview(
        reviewId,
        dryRun,
        "Implementation review status was not updated.",
        review -> implementationReview(review, status, note, review.findings()),
        "Updated implementation review " + reviewId + " to " + status + ".");
  }

  public WriteResult upsertSpecRequirement(
      String specId, String requirementType, Requirement requirement, boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Requirement was not written.",
        spec -> updateRequirement(spec, requirementType, requirement),
        "Upserted " + requirementType + " requirement " + requirement.id() + ".");
  }

  public WriteResult deprecateSpecRequirement(
      String specId,
      String requirementType,
      String requirementId,
      String status,
      String reason,
      String supersededBy,
      String relatedAdr,
      boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Requirement status was not written.",
        spec ->
            deprecateRequirement(
                spec, requirementType, requirementId, status, reason, supersededBy, relatedAdr),
        "Updated " + requirementType + " requirement " + requirementId + " status to " + status + ".");
  }

  public WriteResult upsertSpecAcceptanceCriterion(
      String specId, AcceptanceCriterion acceptanceCriterion, boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Acceptance criterion was not written.",
        spec -> updateAcceptanceCriterion(spec, acceptanceCriterion),
        "Upserted acceptance criterion " + acceptanceCriterion.id() + ".");
  }

  public WriteResult deprecateSpecAcceptanceCriterion(
      String specId,
      String acceptanceCriterionId,
      String status,
      String reason,
      String supersededBy,
      String relatedAdr,
      boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Acceptance criterion status was not written.",
        spec ->
            deprecateAcceptanceCriterion(
                spec, acceptanceCriterionId, status, reason, supersededBy, relatedAdr),
        "Updated acceptance criterion " + acceptanceCriterionId + " status to " + status + ".");
  }

  public WriteResult addSpecOutOfScopeItem(String specId, OutOfScopeItem item, boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Out-of-scope item was not written.",
        spec -> addOutOfScopeItem(spec, item),
        "Added out-of-scope item to " + specId + ".");
  }

  public WriteResult upsertSpecConstraint(String specId, Constraint constraint, boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Constraint was not written.",
        spec -> updateStructuredConstraint(spec, constraint),
        "Upserted structured constraint " + constraint.id() + ".");
  }

  public WriteResult deprecateSpecConstraint(
      String specId,
      String constraintId,
      String status,
      String reason,
      String supersededBy,
      String relatedAdr,
      boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Constraint status was not written.",
        spec -> deprecateConstraint(spec, constraintId, status, reason, supersededBy, relatedAdr),
        "Updated constraint " + constraintId + " status to " + status + ".");
  }

  public WriteResult upsertSpecRepositoryChange(
      String specId, RepositoryChange repositoryChange, boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Repository change was not written.",
        spec -> updateRepositoryChange(spec, repositoryChange),
        "Upserted repository change for " + repositoryChange.repositoryId() + ".");
  }

  public WriteResult addSpecAffectedRepository(String specId,String repositoryId,boolean dryRun) {
    return updateSpec(specId,dryRun,"Affected repository was not written.",spec -> {
      if (spec.affectedRepositories().contains(repositoryId)) return spec;
      var ids=new ArrayList<>(spec.affectedRepositories());
      ids.add(repositoryId);
      return new Spec(spec.id(),spec.title(),spec.status(),spec.owner(),spec.problem(),spec.businessGoal(),
          ids,spec.affectedBoundedContexts(),spec.functionalRequirements(),spec.nonFunctionalRequirements(),
          spec.acceptanceCriteria(),spec.constraints(),spec.structuredConstraints(),spec.affectedComponents(),
          spec.outOfScope(),spec.openQuestions(),spec.repositoryChanges(),spec.metadata(),spec.changeLog(),
          spec.supersededBy(),spec.supersedes(),spec.statusNote(),spec.relatedSpecs(),spec.relatedAdrLinks(),
          spec.relatedAdrs(),spec.sourcePath());
    },"Added affected repository "+repositoryId+".");
  }

  public WriteResult upsertSpecAffectedComponent(
      String specId, ComponentRef affectedComponent, boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Affected component was not written.",
        spec -> updateAffectedComponent(spec, affectedComponent),
        "Upserted affected component for " + affectedComponent.repositoryId() + ".");
  }

  public WriteResult updateSpecStatus(
      String specId, String status, String note, boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Spec status was not written.",
        spec -> updateSpecStatus(spec, status),
        "Updated spec " + specId + " status to " + status + ".");
  }

  public WriteResult upsertSpecMetadata(String specId, SpecMetadata metadata, boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Spec metadata was not written.",
        spec -> updateSpecMetadata(spec, metadata),
        "Upserted metadata for spec " + specId + ".");
  }

  public WriteResult upsertSpecSummary(
      String specId,
      String title,
      String owner,
      String problem,
      String businessGoal,
      boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Spec summary was not written.",
        spec -> updateSpecSummary(spec, title, owner, problem, businessGoal),
        "Updated summary fields for spec " + specId + ".");
  }

  public WriteResult appendSpecChange(String specId, ChangeLogEntry change, boolean dryRun) {
    return updateSpec(
        specId,
        dryRun,
        "Spec change log entry was not written.",
        spec -> appendSpecChange(spec, change),
        "Upserted change log entry " + change.id() + " for spec " + specId + ".");
  }

  public WriteResult upsertSpecRelatedAdr(
      String specId, String adrId, String type, String note, boolean dryRun) {
    if (findAdrPath(adrId) == null) {
      return result(false, dryRun, adrsDir(), "Spec related ADR was not written.", new WriteValidation(List.of("Unknown adrId: " + adrId), List.of()), null);
    }
    return updateSpec(
        specId,
        dryRun,
        "Spec related ADR was not written.",
        spec -> upsertSpecRelatedAdr(spec, adrId, type, "active", note),
        "Upserted related ADR " + adrId + " for spec " + specId + ".");
  }

  public WriteResult deprecateSpecRelatedAdr(
      String specId, String adrId, String reason, boolean dryRun) {
    if (findAdrPath(adrId) == null) {
      return result(false, dryRun, adrsDir(), "Spec related ADR status was not written.", new WriteValidation(List.of("Unknown adrId: " + adrId), List.of()), null);
    }
    return updateSpec(
        specId,
        dryRun,
        "Spec related ADR status was not written.",
        spec -> upsertSpecRelatedAdr(spec, adrId, "deprecated", "deprecated", reason),
        "Deprecated related ADR " + adrId + " for spec " + specId + ".");
  }

  public WriteResult upsertSpecRelatedSpec(
      String specId, String relatedSpecId, String type, String note, boolean dryRun) {
    try {
      if (findSpec(relatedSpecId) == null) {
        return result(false, dryRun, specsDir(), "Spec relation was not written.", new WriteValidation(List.of("Unknown relatedSpecId: " + relatedSpecId), List.of()), null);
      }
    } catch (IOException e) {
      return result(false, dryRun, specsDir(), "Spec relation was not written.", new WriteValidation(List.of(e.getMessage()), List.of()), null);
    }
    return updateSpec(
        specId,
        dryRun,
        "Spec relation was not written.",
        spec -> upsertSpecRelatedSpec(spec, relatedSpecId, type, "active", note),
        "Upserted related spec " + relatedSpecId + " for spec " + specId + ".");
  }

  public WriteResult deprecateSpecRelatedSpec(
      String specId, String relatedSpecId, String reason, boolean dryRun) {
    try {
      if (findSpec(relatedSpecId) == null) {
        return result(false, dryRun, specsDir(), "Spec relation status was not written.", new WriteValidation(List.of("Unknown relatedSpecId: " + relatedSpecId), List.of()), null);
      }
    } catch (IOException e) {
      return result(false, dryRun, specsDir(), "Spec relation status was not written.", new WriteValidation(List.of(e.getMessage()), List.of()), null);
    }
    return updateSpec(
        specId,
        dryRun,
        "Spec relation status was not written.",
        spec -> upsertSpecRelatedSpec(spec, relatedSpecId, "deprecated", "deprecated", reason),
        "Deprecated related spec " + relatedSpecId + " for spec " + specId + ".");
  }

  public WriteResult supersedeSpec(
      String oldSpecId, String newSpecId, String reason, String relatedAdr, boolean dryRun) {
    try {
      if (reason == null || reason.isBlank()) {
        throw new IllegalArgumentException("reason is required.");
      }
      SpecFile oldFile = findSpec(oldSpecId);
      SpecFile newFile = findSpec(newSpecId);
      if (oldFile == null || newFile == null) {
        List<String> errors = new ArrayList<>();
        if (oldFile == null) errors.add("Unknown oldSpecId: " + oldSpecId);
        if (newFile == null) errors.add("Unknown newSpecId: " + newSpecId);
        return result(false, dryRun, specsDir(), "Spec superseding was not written.", new WriteValidation(errors, List.of()), null);
      }
      validator.validateKnownWriteTarget(root, oldFile.path());
      validator.validateKnownWriteTarget(root, newFile.path());
      Spec oldUpdated =
          appendSpecChange(
              updateSpecSuperseded(oldFile.document().spec, newSpecId, reason),
              new ChangeLogEntry(
                  "superseded-by-" + newSpecId,
                  java.time.LocalDate.now().toString(),
                  "Spec superseded by " + newSpecId + ".",
                  reason,
                  relatedAdr,
                  null));
      Spec newUpdated =
          appendSpecChange(
              updateSpecSupersedes(newFile.document().spec, oldSpecId),
              new ChangeLogEntry(
                  "supersedes-" + oldSpecId,
                  java.time.LocalDate.now().toString(),
                  "Spec supersedes " + oldSpecId + ".",
                  reason,
                  relatedAdr,
                  null));
      WriteValidation oldValidation = validator.validateSpec(root, oldUpdated);
      WriteValidation newValidation = validator.validateSpec(root, newUpdated);
      WriteValidation validation =
          new WriteValidation(
              concat(oldValidation.errors(), newValidation.errors()),
              concat(oldValidation.warnings(), newValidation.warnings()));
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, oldFile.path(), "Spec superseding was not written.", validation, oldUpdated);
      }
      boolean changed =
          !oldUpdated.equals(oldFile.document().spec) || !newUpdated.equals(newFile.document().spec);
      if (changed && !dryRun) {
        oldFile.document().schemaVersion = "1.1";
        oldFile.document().spec = oldUpdated;
        newFile.document().schemaVersion = "1.1";
        newFile.document().spec = newUpdated;
        writeAtomically(oldFile.path(), oldFile.document());
        writeAtomically(newFile.path(), newFile.document());
        reindexSpec(oldFile.path(), oldSpecId);
        reindexSpec(newFile.path(), newSpecId);
      }
      return result(
          changed,
          dryRun,
          oldFile.path(),
          changed ? "Superseded spec " + oldSpecId + " with " + newSpecId + "." : "No changes for spec superseding.",
          validation,
          Map.of("oldSpec", oldUpdated, "newSpec", newUpdated));
    } catch (IOException | IllegalArgumentException e) {
      return result(false, dryRun, specsDir(), "Spec superseding was not written.", new WriteValidation(List.of(e.getMessage()), List.of()), null);
    }
  }

  public WriteResult upsertAdrConsequence(
      String adrId, String consequence, boolean dryRun) {
    try {
      Path target = findAdrPath(adrId);
      if (target == null) {
        WriteValidation validation = new WriteValidation(List.of("Unknown adrId: " + adrId), List.of());
        return result(false, dryRun, adrsDir(), "ADR consequence was not written.", validation, null);
      }
      validator.validateKnownWriteTarget(root, target);
      YamlDocuments doc = yaml.read(target);
      Adr original = doc.adr;
      List<String> consequences = new ArrayList<>(nvl(original.consequences()));
      boolean exists = consequences.stream().anyMatch(c -> c.equalsIgnoreCase(consequence));
      if (!exists) consequences.add(consequence);
      Adr updated =
          new Adr(
              original.id(),
              original.title(),
              original.status(),
              original.date(),
              original.context(),
              original.decision(),
              original.supersededBy(),
              original.statusNote(),
              consequences,
              original.affectedRepositories(),
              original.relatedSpecs(),
              original.changeLog(),
              original.supersedes(),
              original.sourcePath());
      WriteValidation validation = validator.validateAdr(root, updated);
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, target, "ADR consequence was not written.", validation, updated);
      }
      boolean changed = !updated.equals(original);
      doc.schemaVersion = "1.1";
      doc.adr = updated;
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      String summary = changed ? "Upserted consequence for ADR " + adrId + "." : "No changes for ADR " + adrId + ".";
      return result(changed, dryRun, target, summary, validation, updated);
    } catch (IOException | IllegalArgumentException e) {
      WriteValidation validation = new WriteValidation(List.of(e.getMessage()), List.of());
      return result(false, dryRun, adrsDir(), "ADR consequence was not written.", validation, null);
    }
  }

  public WriteResult updateAdrStatus(
      String adrId, String status, String supersededBy, String note, boolean dryRun) {
    try {
      Path target = findAdrPath(adrId);
      if (target == null) {
        WriteValidation validation = new WriteValidation(List.of("Unknown adrId: " + adrId), List.of());
        return result(false, dryRun, adrsDir(), "ADR status was not written.", validation, null);
      }
      validator.validateKnownWriteTarget(root, target);
      YamlDocuments doc = yaml.read(target);
      Adr original = doc.adr;
      Adr updated =
          new Adr(
              original.id(),
              original.title(),
              status,
              original.date(),
              original.context(),
              original.decision(),
              supersededBy == null || supersededBy.isBlank() ? original.supersededBy() : supersededBy,
              note == null || note.isBlank() ? original.statusNote() : note,
              original.consequences(),
              original.affectedRepositories(),
              original.relatedSpecs(),
              original.changeLog(),
              original.supersedes(),
              original.sourcePath());
      WriteValidation validation = validator.validateAdr(root, updated);
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, target, "ADR status was not written.", validation, updated);
      }
      boolean changed = !updated.equals(original);
      doc.schemaVersion = "1.1";
      doc.adr = updated;
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      String summary = changed ? "Updated ADR " + adrId + " status to " + status + "." : "No changes for ADR " + adrId + ".";
      return result(changed, dryRun, target, summary, validation, updated);
    } catch (IOException | IllegalArgumentException e) {
      WriteValidation validation = new WriteValidation(List.of(e.getMessage()), List.of());
      return result(false, dryRun, adrsDir(), "ADR status was not written.", validation, null);
    }
  }

  public WriteResult appendAdrChange(String adrId, ChangeLogEntry change, boolean dryRun) {
    try {
      Path target = findAdrPath(adrId);
      if (target == null) {
        WriteValidation validation = new WriteValidation(List.of("Unknown adrId: " + adrId), List.of());
        return result(false, dryRun, adrsDir(), "ADR change log entry was not written.", validation, null);
      }
      validator.validateKnownWriteTarget(root, target);
      validateChangeLogEntry(change);
      YamlDocuments doc = yaml.read(target);
      Adr original = doc.adr;
      List<ChangeLogEntry> changeLog = upsertChange(original.changeLog(), change);
      Adr updated =
          new Adr(
              original.id(),
              original.title(),
              original.status(),
              original.date(),
              original.context(),
              original.decision(),
              original.supersededBy(),
              original.statusNote(),
              original.consequences(),
              original.affectedRepositories(),
              original.relatedSpecs(),
              changeLog,
              original.supersedes(),
              original.sourcePath());
      WriteValidation validation = validator.validateAdr(root, updated);
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, target, "ADR change log entry was not written.", validation, updated);
      }
      boolean changed = !updated.equals(original);
      doc.schemaVersion = "1.1";
      doc.adr = updated;
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      String summary = changed ? "Upserted change log entry " + change.id() + " for ADR " + adrId + "." : "No changes for ADR " + adrId + ".";
      return result(changed, dryRun, target, summary, validation, updated);
    } catch (IOException | IllegalArgumentException e) {
      WriteValidation validation = new WriteValidation(List.of(e.getMessage()), List.of());
      return result(false, dryRun, adrsDir(), "ADR change log entry was not written.", validation, null);
    }
  }

  public WriteResult supersedeAdr(
      String oldAdrId, String newAdrId, String reason, boolean dryRun) {
    try {
      if (reason == null || reason.isBlank()) {
        throw new IllegalArgumentException("reason is required.");
      }
      Path oldPath = findAdrPath(oldAdrId);
      Path newPath = findAdrPath(newAdrId);
      if (oldPath == null || newPath == null) {
        List<String> errors = new ArrayList<>();
        if (oldPath == null) errors.add("Unknown oldAdrId: " + oldAdrId);
        if (newPath == null) errors.add("Unknown newAdrId: " + newAdrId);
        return result(false, dryRun, adrsDir(), "ADR superseding was not written.", new WriteValidation(errors, List.of()), null);
      }
      validator.validateKnownWriteTarget(root, oldPath);
      validator.validateKnownWriteTarget(root, newPath);
      YamlDocuments oldDoc = yaml.read(oldPath);
      YamlDocuments newDoc = yaml.read(newPath);
      Adr oldUpdated = updateAdrSuperseded(oldDoc.adr, newAdrId, reason);
      Adr newUpdated = updateAdrSupersedes(newDoc.adr, oldAdrId, reason);
      WriteValidation oldValidation = validator.validateAdr(root, oldUpdated);
      WriteValidation newValidation = validator.validateAdr(root, newUpdated);
      WriteValidation validation =
          new WriteValidation(
              concat(oldValidation.errors(), newValidation.errors()),
              concat(oldValidation.warnings(), newValidation.warnings()));
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, oldPath, "ADR superseding was not written.", validation, oldUpdated);
      }
      boolean changed = !oldUpdated.equals(oldDoc.adr) || !newUpdated.equals(newDoc.adr);
      if (changed && !dryRun) {
        oldDoc.schemaVersion = "1.1";
        oldDoc.adr = oldUpdated;
        newDoc.schemaVersion = "1.1";
        newDoc.adr = newUpdated;
        writeAtomically(oldPath, oldDoc);
        writeAtomically(newPath, newDoc);
        reindex();
      }
      return result(
          changed,
          dryRun,
          oldPath,
          changed ? "Superseded ADR " + oldAdrId + " with " + newAdrId + "." : "No changes for ADR superseding.",
          validation,
          Map.of("oldAdr", oldUpdated, "newAdr", newUpdated));
    } catch (IOException | IllegalArgumentException e) {
      return result(false, dryRun, adrsDir(), "ADR superseding was not written.", new WriteValidation(List.of(e.getMessage()), List.of()), null);
    }
  }

  public WriteValidation validateWorkspace(boolean strict) {
    WorkspaceFingerprint fingerprint = fingerprint();
    if (validationCache != null
        && validationCache.strict() == strict
        && validationCache.fingerprint().equals(fingerprint)) {
      return validationCache.validation();
    }
    WriteValidation validation = validator.validateWorkspace(root, strict);
    validationCache = new ValidationCache(strict, fingerprint, validation);
    return validation;
  }

  public WriteValidation validateSpecRepositoryCoverage(String specId, boolean strict) {
    try {
      SpecFile specFile = findSpec(specId);
      if (specFile == null) {
        return new WriteValidation(List.of("Unknown specId: " + specId), List.of());
      }
      WriteValidation validation = validator.validateSpec(root, specFile.document().spec);
      WriteValidation coverage =
          validator.validateSpecRepositoryCoverage(root, specFile.document().spec, strict);
      return new WriteValidation(
          concat(validation.errors(), coverage.errors()),
          concat(validation.warnings(), coverage.warnings()));
    } catch (IOException e) {
      return new WriteValidation(List.of(e.getMessage()), List.of());
    }
  }

  public WriteValidation validateSpecConsistency(String specId, boolean strict) {
    return validator.validateSpecConsistency(root, specId, strict);
  }

  public Map<String, Object> suggestNextRequirementId(String specId, String requirementType) {
    try {
      SpecFile specFile = findSpec(specId);
      if (specFile == null) return Map.of("errors", List.of("Unknown specId: " + specId));
      String prefix =
          "nonFunctional".equals(requirementType) ? "NFR" : "functional".equals(requirementType) ? "FR" : null;
      if (prefix == null) {
        return Map.of("errors", List.of("requirementType must be functional or nonFunctional."));
      }
      List<String> ids =
          "functional".equals(requirementType)
              ? nvl(specFile.document().spec.functionalRequirements()).stream().map(Requirement::id).toList()
              : nvl(specFile.document().spec.nonFunctionalRequirements()).stream().map(Requirement::id).toList();
      return nextId(prefix, ids);
    } catch (IOException e) {
      return Map.of("errors", List.of(e.getMessage()));
    }
  }

  public Map<String, Object> suggestNextAcceptanceCriterionId(String specId) {
    try {
      SpecFile specFile = findSpec(specId);
      if (specFile == null) return Map.of("errors", List.of("Unknown specId: " + specId));
      return nextId(
          "AC",
          nvl(specFile.document().spec.acceptanceCriteria()).stream()
              .map(AcceptanceCriterion::id)
              .toList());
    } catch (IOException e) {
      return Map.of("errors", List.of(e.getMessage()));
    }
  }

  public Map<String, Object> suggestNextConstraintId(String specId) {
    try {
      SpecFile specFile = findSpec(specId);
      if (specFile == null) return Map.of("errors", List.of("Unknown specId: " + specId));
      return nextId(
          "CON",
          nvl(specFile.document().spec.structuredConstraints()).stream()
              .map(Constraint::id)
              .toList());
    } catch (IOException e) {
      return Map.of("errors", List.of(e.getMessage()));
    }
  }

  public void validateKnownWriteTarget(Path target) {
    validator.validateKnownWriteTarget(root, target);
  }

  private WriteResult updateRepository(
      String repositoryId,
      boolean dryRun,
      String failureSummary,
      RepositoryUpdater updater,
      String successSummary) {
    Path target = repositoriesFile();
    validator.validateKnownWriteTarget(root, target);
    try {
      YamlDocuments doc = readOrNew(target);
      List<RepositoryDefinition> repositories = new ArrayList<>(nvl(doc.repositories));
      Optional<RepositoryDefinition> original =
          repositories.stream().filter(r -> r.id().equals(repositoryId)).findFirst();
      if (original.isEmpty()) {
        return result(
            false,
            dryRun,
            target,
            failureSummary,
            new WriteValidation(List.of("Unknown repositoryId: " + repositoryId), List.of()),
            null);
      }
      RepositoryDefinition updated = updater.update(original.get());
      WriteValidation validation = validator.validateRepository(updated);
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, target, failureSummary, validation, updated);
      }
      repositories.removeIf(r -> r.id().equals(repositoryId));
      repositories.add(updated);
      boolean changed = !updated.equals(original.get());
      if (changed && !original.get().components().equals(updated.components())
          && Files.exists(archContextDir.resolve(WorkspaceFormatService.MANIFEST))) {
        var manifest=new WorkspaceFormatService().read(root);
        new ArchitectureContextService().model(root,manifest,repositories);
      }
      doc.schemaVersion = "1.1";
      doc.repositories = repositories;
      if (changed && !dryRun) {
        writeAtomically(target, doc);
        reindex();
      }
      String summary = changed ? successSummary : "No changes for repository " + repositoryId + ".";
      return result(changed, dryRun, target, summary, validation, updated);
    } catch (IOException e) {
      return result(
          false,
          dryRun,
          target,
          failureSummary,
          new WriteValidation(List.of(e.getMessage()), List.of()),
          null);
    }
  }

  private WriteResult updateSpec(
      String specId,
      boolean dryRun,
      String failureSummary,
      SpecUpdater updater,
      String successSummary) {
    try {
      SpecFile specFile = findSpec(specId);
      if (specFile == null) {
        WriteValidation validation =
            new WriteValidation(List.of("Unknown specId: " + specId), List.of());
        return result(false, dryRun, specsDir(), failureSummary, validation, null);
      }
      validator.validateKnownWriteTarget(root, specFile.path());
      Spec original = specFile.document().spec;
      Spec updated = updater.update(original);
      WriteValidation validation = validator.validateSpec(root, updated);
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, specFile.path(), failureSummary, validation, updated);
      }

      boolean changed = !updated.equals(original);
      specFile.document().schemaVersion = "1.1";
      specFile.document().spec = updated;
      if (changed && !dryRun) {
        writeAtomically(specFile.path(), specFile.document());
        reindexSpec(specFile.path(), original.id());
      }
      String summary = changed ? successSummary : "No changes for spec " + specId + ".";
      return result(changed, dryRun, specFile.path(), summary, validation, updated);
    } catch (IOException | IllegalArgumentException e) {
      WriteValidation validation = new WriteValidation(List.of(e.getMessage()), List.of());
      return result(false, dryRun, specsDir(), failureSummary, validation, null);
    }
  }

  private WriteResult updateImplementationReview(
      String reviewId,
      boolean dryRun,
      String failureSummary,
      ReviewUpdater updater,
      String successSummary) {
    ReviewFile reviewFile = findImplementationReview(reviewId);
    if (reviewFile == null) {
      return result(
          false,
          dryRun,
          reviewsDir(),
          failureSummary,
          new WriteValidation(List.of("Unknown reviewId: " + reviewId), List.of()),
          null);
    }
    try {
      validator.validateKnownWriteTarget(root, reviewFile.path());
      ImplementationReview original = reviewFile.document().implementationReview;
      ImplementationReview updated = updater.update(original);
      WriteValidation validation = validator.validateImplementationReview(root, updated);
      if (!validation.errors().isEmpty()) {
        return result(false, dryRun, reviewFile.path(), failureSummary, validation, updated);
      }
      boolean changed = !updated.equals(original);
      reviewFile.document().schemaVersion = "1.1";
      reviewFile.document().implementationReview = updated;
      if (changed && !dryRun) {
        writeAtomically(reviewFile.path(), reviewFile.document());
        reindexReview(reviewFile.path(), original.id());
      }
      String summary = changed ? successSummary : "No changes for review " + reviewId + ".";
      return result(changed, dryRun, reviewFile.path(), summary, validation, updated);
    } catch (IOException | IllegalArgumentException e) {
      return result(
          false,
          dryRun,
          reviewFile.path(),
          failureSummary,
          new WriteValidation(List.of(e.getMessage()), List.of()),
          null);
    }
  }

  private ImplementationReview implementationReview(
      ImplementationReview review,
      String status,
      String statusNote,
      List<ReviewFinding> findings) {
    return new ImplementationReview(
        review.id(),
        review.specId(),
        review.repositoryId(),
        review.branch(),
        review.commit(),
        review.reviewer(),
        review.reviewDate(),
        status,
        review.summary(),
        statusNote,
        findings,
        review.sourcePath());
  }

  private Spec updateRequirement(Spec spec, String requirementType, Requirement requirement) {
    if (!"functional".equals(requirementType) && !"nonFunctional".equals(requirementType)) {
      throw new IllegalArgumentException("requirementType must be functional or nonFunctional.");
    }
    List<Requirement> functional = new ArrayList<>(nvl(spec.functionalRequirements()));
    List<Requirement> nonFunctional = new ArrayList<>(nvl(spec.nonFunctionalRequirements()));
    List<Requirement> target = "functional".equals(requirementType) ? functional : nonFunctional;
    target.removeIf(r -> r.id().equals(requirement.id()));
    target.add(requirement);
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        functional,
        nonFunctional,
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec deprecateRequirement(
      Spec spec,
      String requirementType,
      String requirementId,
      String status,
      String reason,
      String supersededBy,
      String relatedAdr) {
    validateDeprecation(status, reason);
    if (!"functional".equals(requirementType) && !"nonFunctional".equals(requirementType)) {
      throw new IllegalArgumentException("requirementType must be functional or nonFunctional.");
    }
    List<Requirement> functional = new ArrayList<>(nvl(spec.functionalRequirements()));
    List<Requirement> nonFunctional = new ArrayList<>(nvl(spec.nonFunctionalRequirements()));
    List<Requirement> target = "functional".equals(requirementType) ? functional : nonFunctional;
    boolean updated = false;
    for (int i = 0; i < target.size(); i++) {
      Requirement requirement = target.get(i);
      if (requirementId.equals(requirement.id())) {
        target.set(
            i,
            new Requirement(
                requirement.id(),
                requirement.description(),
                status,
                reason,
                supersededBy,
                relatedAdr));
        updated = true;
        break;
      }
    }
    if (!updated) {
      throw new IllegalArgumentException("Unknown requirementId in spec " + spec.id() + ": " + requirementId);
    }
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        functional,
        nonFunctional,
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec deprecateAcceptanceCriterion(
      Spec spec,
      String acceptanceCriterionId,
      String status,
      String reason,
      String supersededBy,
      String relatedAdr) {
    validateDeprecation(status, reason);
    List<AcceptanceCriterion> criteria = new ArrayList<>(nvl(spec.acceptanceCriteria()));
    boolean updated = false;
    for (int i = 0; i < criteria.size(); i++) {
      AcceptanceCriterion criterion = criteria.get(i);
      if (acceptanceCriterionId.equals(criterion.id())) {
        criteria.set(
            i,
            new AcceptanceCriterion(
                criterion.id(),
                criterion.description(),
                status,
                reason,
                supersededBy,
                relatedAdr));
        updated = true;
        break;
      }
    }
    if (!updated) {
      throw new IllegalArgumentException(
          "Unknown acceptanceCriterionId in spec " + spec.id() + ": " + acceptanceCriterionId);
    }
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        criteria,
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec updateAcceptanceCriterion(Spec spec, AcceptanceCriterion acceptanceCriterion) {
    List<AcceptanceCriterion> criteria = new ArrayList<>(nvl(spec.acceptanceCriteria()));
    criteria.removeIf(c -> c.id().equals(acceptanceCriterion.id()));
    criteria.add(acceptanceCriterion);
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        criteria,
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec addOutOfScopeItem(Spec spec, OutOfScopeItem item) {
    List<OutOfScopeItem> items = new ArrayList<>(nvl(spec.outOfScope()));
    boolean exists =
        items.stream().anyMatch(i -> i.description().equalsIgnoreCase(item.description()));
    if (!exists) items.add(item);
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        items,
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec updateStructuredConstraint(Spec spec, Constraint constraint) {
    List<Constraint> constraints = new ArrayList<>(nvl(spec.structuredConstraints()));
    constraints.removeIf(c -> c.id().equals(constraint.id()));
    constraints.add(constraint);
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        constraints,
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec deprecateConstraint(
      Spec spec,
      String constraintId,
      String status,
      String reason,
      String supersededBy,
      String relatedAdr) {
    validateDeprecation(status, reason);
    List<Constraint> constraints = new ArrayList<>(nvl(spec.structuredConstraints()));
    boolean updated = false;
    for (int i = 0; i < constraints.size(); i++) {
      Constraint constraint = constraints.get(i);
      if (constraintId.equals(constraint.id())) {
        constraints.set(
            i,
            new Constraint(
                constraint.id(),
                constraint.title(),
                constraint.description(),
                status,
                reason,
                supersededBy,
                relatedAdr));
        updated = true;
        break;
      }
    }
    if (!updated) {
      throw new IllegalArgumentException("Unknown constraintId in spec " + spec.id() + ": " + constraintId);
    }
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        constraints,
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private void validateDeprecation(String status, String reason) {
    if (!Set.of("obsolete", "superseded", "rejected").contains(status)) {
      throw new IllegalArgumentException("status must be obsolete, superseded, or rejected.");
    }
    if (reason == null || reason.isBlank()) {
      throw new IllegalArgumentException("reason is required when deprecating an item.");
    }
  }

  private Spec updateRepositoryChange(Spec spec, RepositoryChange repositoryChange) {
    List<RepositoryChange> repositoryChanges = new ArrayList<>(nvl(spec.repositoryChanges()));
    repositoryChanges.removeIf(c -> c.repositoryId().equals(repositoryChange.repositoryId()));
    repositoryChanges.add(repositoryChange);
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        repositoryChanges,
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec updateAffectedComponent(Spec spec, ComponentRef affectedComponent) {
    List<ComponentRef> affectedComponents = new ArrayList<>(nvl(spec.affectedComponents()));
    affectedComponents.removeIf(c -> sameAffectedComponent(c, affectedComponent));
    affectedComponents.add(affectedComponent);
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        affectedComponents,
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec updateSpecStatus(Spec spec, String status) {
    return spec(
        spec.id(),
        spec.title(),
        status,
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec updateSpecMetadata(Spec spec, SpecMetadata metadata) {
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        metadata,
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec updateSpecSummary(
      Spec spec, String title, String owner, String problem, String businessGoal) {
    return spec(
        spec.id(),
        title == null || title.isBlank() ? spec.title() : title,
        spec.status(),
        owner == null || owner.isBlank() ? spec.owner() : owner,
        problem == null || problem.isBlank() ? spec.problem() : problem,
        businessGoal == null || businessGoal.isBlank() ? spec.businessGoal() : businessGoal,
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec appendSpecChange(Spec spec, ChangeLogEntry change) {
    validateChangeLogEntry(change);
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        upsertChange(spec.changeLog(), change),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec updateSpecSuperseded(Spec spec, String newSpecId, String reason) {
    return spec(
        spec.id(),
        spec.title(),
        "superseded",
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        newSpecId,
        nvl(spec.supersedes()),
        reason,
        upsertSpecRelation(spec.relatedSpecs(), new SpecRelation(newSpecId, "superseded-by", "active", reason)),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec updateSpecSupersedes(Spec spec, String oldSpecId) {
    List<String> supersedes = addUnique(spec.supersedes(), oldSpecId);
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        supersedes,
        spec.statusNote(),
        upsertSpecRelation(spec.relatedSpecs(), new SpecRelation(oldSpecId, "supersedes", "active", null)),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Spec upsertSpecRelatedAdr(
      Spec spec, String adrId, String type, String status, String note) {
    if (adrId == null || adrId.isBlank()) throw new IllegalArgumentException("adrId is required.");
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        nvl(spec.relatedSpecs()),
        upsertAdrRelation(spec.relatedAdrLinks(), new AdrRelation(adrId, type, status, note)),
        addUnique(spec.relatedAdrs(), adrId),
        spec.sourcePath());
  }

  private Spec upsertSpecRelatedSpec(
      Spec spec, String relatedSpecId, String type, String status, String note) {
    if (relatedSpecId == null || relatedSpecId.isBlank()) {
      throw new IllegalArgumentException("relatedSpecId is required.");
    }
    return spec(
        spec.id(),
        spec.title(),
        spec.status(),
        spec.owner(),
        spec.problem(),
        spec.businessGoal(),
        nvl(spec.affectedRepositories()),
        nvl(spec.affectedBoundedContexts()),
        nvl(spec.functionalRequirements()),
        nvl(spec.nonFunctionalRequirements()),
        nvl(spec.acceptanceCriteria()),
        nvl(spec.constraints()),
        nvl(spec.structuredConstraints()),
        nvl(spec.affectedComponents()),
        nvl(spec.outOfScope()),
        nvl(spec.openQuestions()),
        nvl(spec.repositoryChanges()),
        spec.metadata(),
        nvl(spec.changeLog()),
        spec.supersededBy(),
        nvl(spec.supersedes()),
        spec.statusNote(),
        upsertSpecRelation(spec.relatedSpecs(), new SpecRelation(relatedSpecId, type, status, note)),
        nvl(spec.relatedAdrLinks()),
        nvl(spec.relatedAdrs()),
        spec.sourcePath());
  }

  private Adr updateAdrSuperseded(Adr adr, String newAdrId, String reason) {
    return new Adr(
        adr.id(),
        adr.title(),
        "superseded",
        adr.date(),
        adr.context(),
        adr.decision(),
        newAdrId,
        reason,
        adr.consequences(),
        adr.affectedRepositories(),
        adr.relatedSpecs(),
        upsertChange(
            adr.changeLog(),
            new ChangeLogEntry(
                "superseded-by-" + newAdrId,
                java.time.LocalDate.now().toString(),
                "ADR superseded by " + newAdrId + ".",
                reason,
                newAdrId,
                null)),
        adr.supersedes(),
        adr.sourcePath());
  }

  private Adr updateAdrSupersedes(Adr adr, String oldAdrId, String reason) {
    return new Adr(
        adr.id(),
        adr.title(),
        adr.status(),
        adr.date(),
        adr.context(),
        adr.decision(),
        adr.supersededBy(),
        adr.statusNote(),
        adr.consequences(),
        adr.affectedRepositories(),
        adr.relatedSpecs(),
        upsertChange(
            adr.changeLog(),
            new ChangeLogEntry(
                "supersedes-" + oldAdrId,
                java.time.LocalDate.now().toString(),
                "ADR supersedes " + oldAdrId + ".",
                reason,
                oldAdrId,
                null)),
        addUnique(adr.supersedes(), oldAdrId),
        adr.sourcePath());
  }

  private List<ChangeLogEntry> upsertChange(List<ChangeLogEntry> existing, ChangeLogEntry change) {
    List<ChangeLogEntry> changes = new ArrayList<>(nvl(existing));
    changes.removeIf(c -> change.id().equals(c.id()));
    changes.add(change);
    return changes;
  }

  private List<SpecRelation> upsertSpecRelation(List<SpecRelation> existing, SpecRelation relation) {
    List<SpecRelation> relations = new ArrayList<>(nvl(existing));
    relations.removeIf(r -> relation.specId().equals(r.specId()));
    relations.add(relation);
    return relations;
  }

  private List<AdrRelation> upsertAdrRelation(List<AdrRelation> existing, AdrRelation relation) {
    List<AdrRelation> relations = new ArrayList<>(nvl(existing));
    relations.removeIf(r -> relation.adrId().equals(r.adrId()));
    relations.add(relation);
    return relations;
  }

  private List<String> addUnique(List<String> existing, String value) {
    List<String> values = new ArrayList<>(nvl(existing));
    if (value != null && !value.isBlank() && values.stream().noneMatch(value::equals)) {
      values.add(value);
    }
    return values;
  }

  private Map<String, Object> nextId(String prefix, List<String> existingIds) {
    int max =
        nvl(existingIds).stream()
            .filter(id -> id != null && id.matches(prefix + "-\\d+"))
            .map(id -> id.substring((prefix + "-").length()))
            .mapToInt(Integer::parseInt)
            .max()
            .orElse(0);
    String next = prefix + "-" + String.format("%02d", max + 1);
    return Map.of("prefix", prefix, "nextId", next, "existingIds", nvl(existingIds));
  }

  private void validateChangeLogEntry(ChangeLogEntry change) {
    if (change == null) throw new IllegalArgumentException("change is required.");
    if (change.id() == null || change.id().isBlank()) {
      throw new IllegalArgumentException("change id is required.");
    }
    if (change.date() == null || change.date().isBlank()) {
      throw new IllegalArgumentException("change date is required.");
    }
    if (change.summary() == null || change.summary().isBlank()) {
      throw new IllegalArgumentException("change summary is required.");
    }
    if (change.reason() == null || change.reason().isBlank()) {
      throw new IllegalArgumentException("change reason is required.");
    }
  }

  private boolean sameAffectedComponent(ComponentRef left, ComponentRef right) {
    return Objects.equals(left.repositoryId(), right.repositoryId())
        && Objects.equals(left.componentId(), right.componentId())
        && Objects.equals(left.path(), right.path());
  }

  private Spec spec(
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
    return new Spec(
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
        repositoryChanges,
        metadata,
        changeLog,
        supersededBy,
        supersedes,
        statusNote,
        relatedSpecs,
        relatedAdrLinks,
        relatedAdrs,
        sourcePath);
  }

  private SpecFile findSpec(String specId) throws IOException {
    if (!Files.isDirectory(specsDir())) return null;
    try (var paths = Files.list(specsDir())) {
      for (Path path :
          paths.filter(p -> p.getFileName().toString().endsWith(".yaml")).sorted().toList()) {
        YamlDocuments doc = yaml.read(path);
        if (doc.spec != null && specId.equals(doc.spec.id())) {
          return new SpecFile(path, doc);
        }
      }
    }
    return null;
  }

  private Path findAdrPath(String adrId) {
    if (!Files.isDirectory(adrsDir())) return null;
    try (var paths = Files.list(adrsDir())) {
      for (Path path :
          paths.filter(p -> p.getFileName().toString().endsWith(".yaml")).sorted().toList()) {
        YamlDocuments doc = yaml.read(path);
        if (doc.adr != null && adrId.equals(doc.adr.id())) {
          return path;
        }
      }
    } catch (IOException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
    return null;
  }

  private Path findGuidelinePath(String guidelineId) {
    if (!Files.isDirectory(guidelinesDir())) return null;
    try (var paths = Files.list(guidelinesDir())) {
      for (Path path :
          paths.filter(p -> p.getFileName().toString().endsWith(".yaml")).sorted().toList()) {
        YamlDocuments doc = yaml.read(path);
        if (doc.guideline != null && guidelineId.equals(doc.guideline.id())) {
          return path;
        }
      }
    } catch (IOException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
    return null;
  }

  private ReviewFile findImplementationReview(String reviewId) {
    if (!Files.isDirectory(reviewsDir())) return null;
    try (var paths = Files.list(reviewsDir())) {
      for (Path path :
          paths.filter(p -> p.getFileName().toString().endsWith(".yaml")).sorted().toList()) {
        YamlDocuments doc = yaml.read(path);
        if (doc.implementationReview != null && reviewId.equals(doc.implementationReview.id())) {
          return new ReviewFile(path, doc);
        }
      }
    } catch (IOException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
    return null;
  }

  private YamlDocuments readOrNew(Path path) throws IOException {
    return Files.exists(path) ? yaml.read(path) : new YamlDocuments();
  }

  private void writeAtomically(Path target, YamlDocuments doc) throws IOException {
    Files.createDirectories(target.getParent());
    Path temp = Files.createTempFile(target.getParent(), target.getFileName().toString(), ".tmp");
    try {
      yaml.write(temp, doc);
      try {
        Files.move(
            temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      } catch (AtomicMoveNotSupportedException e) {
        Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
      }
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  private void reindex() {
    importService.importWorkspace(root);
    validationCache = null;
  }

  private void reindexSpec(Path specFile, String previousSpecId) {
    validationCache = null;
    pendingSpecIndexing =
        SPEC_INDEX_EXECUTOR.submit(
            () -> {
              try {
                importService.importSpecFile(root, specFile, previousSpecId);
              } catch (RuntimeException e) {
                System.err.println("ArchContext spec index refresh failed: " + e.getMessage());
              }
            });
  }

  private void reindexReview(Path reviewFile, String previousReviewId) {
    validationCache = null;
    pendingSpecIndexing =
        SPEC_INDEX_EXECUTOR.submit(
            () -> {
              try {
                importService.importReviewFile(root, reviewFile, previousReviewId);
              } catch (RuntimeException e) {
                System.err.println("ArchContext review index refresh failed: " + e.getMessage());
              }
            });
  }

  public void awaitPendingSpecIndexing() {
    try {
      pendingSpecIndexing.get();
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Interrupted while waiting for spec indexing.", e);
    } catch (ExecutionException e) {
      throw new IllegalStateException("Spec indexing failed.", e);
    }
  }

  private WriteResult result(
      boolean changed,
      boolean dryRun,
      Path updatedFile,
      String summary,
      WriteValidation validation,
      Object object) {
    List<String> files = updatedFile == null ? List.of() : List.of(relative(updatedFile));
    return new WriteResult(changed, dryRun, files, summary, validation, object);
  }

  private List<String> append(List<String> values, String value) {
    List<String> out = new ArrayList<>(values == null ? List.of() : values);
    out.add(value);
    return out;
  }

  private List<String> concat(List<String> first, List<String> second) {
    List<String> out = new ArrayList<>(first == null ? List.of() : first);
    out.addAll(second == null ? List.of() : second);
    return out;
  }

  private Path repositoriesFile() {
    return archContextDir.resolve("repositories.yaml");
  }

  private Path solutionFile() {
    return archContextDir.resolve("solution.yaml");
  }

  private Path specsDir() {
    return archContextDir.resolve("specs");
  }

  private Path adrsDir() {
    return archContextDir.resolve("adrs");
  }

  private Path guidelinesDir() {
    return archContextDir.resolve("guidelines");
  }

  private Path reviewsDir() {
    return archContextDir.resolve("reviews");
  }

  private Path specFile(Spec spec) {
    return specsDir().resolve(slug(spec.id()) + ".yaml");
  }

  private Path adrFile(Adr adr) {
    return adrsDir().resolve(slug(adr.id()) + ".yaml");
  }

  private Path guidelineFile(String guidelineId) {
    return guidelinesDir().resolve(slug(guidelineId) + ".yaml");
  }

  private Path reviewFile(String reviewId) {
    return reviewsDir().resolve(slug(reviewId) + ".yaml");
  }

  private String relative(Path path) {
    return root.relativize(path.toAbsolutePath().normalize()).toString();
  }

  private String slug(String value) {
    if (value == null || value.isBlank()) return "spec";
    return value.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-").replaceAll("(^-|-$)", "");
  }

  private static <T> List<T> nvl(List<T> value) {
    return value == null ? List.of() : value;
  }

  private WorkspaceFingerprint fingerprint() {
    long count = 0;
    long size = 0;
    long modified = 0;
    if (!Files.isDirectory(archContextDir)) return new WorkspaceFingerprint(0, 0, 0);
    try (var paths = Files.walk(archContextDir)) {
      for (Path path :
          paths
              .filter(Files::isRegularFile)
              .filter(p -> p.getFileName().toString().endsWith(".yaml"))
              .sorted()
              .toList()) {
        count++;
        size += Files.size(path);
        modified = Math.max(modified, Files.getLastModifiedTime(path).toMillis());
      }
    } catch (IOException e) {
      throw new IllegalStateException("Cannot fingerprint workspace: " + e.getMessage(), e);
    }
    return new WorkspaceFingerprint(count, size, modified);
  }

  private record SpecFile(Path path, YamlDocuments document) {}

  private record ReviewFile(Path path, YamlDocuments document) {}

  private record WorkspaceFingerprint(long fileCount, long totalSize, long maxModifiedMillis) {}

  private record ValidationCache(
      boolean strict, WorkspaceFingerprint fingerprint, WriteValidation validation) {}

  @FunctionalInterface
  private interface SpecUpdater {
    Spec update(Spec spec);
  }

  @FunctionalInterface
  private interface RepositoryUpdater {
    RepositoryDefinition update(RepositoryDefinition repository);
  }

  @FunctionalInterface
  private interface ReviewUpdater {
    ImplementationReview update(ImplementationReview review);
  }
}
