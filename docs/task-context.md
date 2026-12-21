# Task context

These read-only MCP tools select a temporary subgraph of an ArchiMate 4
workspace. The traversal, detail and coverage policies belong to ArchContext.
They never edit views, infer ownership from a repository name or write inferred
relationships back to YAML.

| Tool | Use |
| --- | --- |
| `get_task_context` | Select a task briefing, applicable rules, explicit evidence and gaps |
| `assess_context` | Check evidence in the selected graph before requesting the full briefing |
| `explain_context` | Inspect paths of alternating element and relationship IDs. Supply `elementId` for edge details |
| `expand_context` | Return the requested element in full with roots, path and governance. Repeat selectors with `elementId` and `revision` |
| `analyze_impact` | Traverse potential consumers and report measured outcomes. Omit `task` here and use `task: impact` for follow-ups |

## Examples

Start the MCP server after running `archcontext import --root examples/loyalty`.
For `get_task_context` try the following arguments.

```json
{
  "task": "implementation",
  "requirementIds": ["credit"],
  "stakeholders": ["Architect"],
  "concerns": ["Customer retention"],
  "detail": "overview",
  "tokenBudget": 1500
}
```

The trace viewpoint includes the app, requirement, outcome and goal. The
example lacks acceptance and contract evidence. A valid path does not close
those gaps. Pass the same arguments with the returned revision and
`"elementId":"app"` to `expand_context`. The app profile and owner are now
visible. Dropping an audience filter changes the scope and invalidates the
revision. For the retention metric, call `analyze_impact` with
`{"requirementIds":["credit"],"detail":"evidence"}`. An observation is not
evidence of causation.

With `examples/sample-workspace` use local requirement IDs within a spec.

```json
{
  "task": "testing",
  "specId": "SPEC-001",
  "requirementIds": ["FR-001", "NFR-001"],
  "repositoryId": "booking-api",
  "detail": "implementation"
}
```

Without a spec use architecture IDs, including generated IDs for projected
requirements. Each request accepts 1–32 distinct requirements. A spec scopes
local IDs and is not an implicit mapping to arbitrary native graph elements.
Repository changes, criteria and components indicate documented scope.
Only explicit model relationships establish realization.

## Selection

The default walk starts simultaneously at the selected requirements. It uses
a stable breadth-first order, with relationship IDs breaking ties. The first
path explains inclusion. The default `maxDepth` is 3 with a range of 0–8.
A walk above 5,000 elements or 15,000 relationships fails with a scope error.

- Implementation follows incoming realization to implementations, outgoing
  realization toward goals, providers via incoming Serving, and downstream
  Access, Flow and Triggering. Shared outcomes do not pull in sibling
  requirements through reverse realization.
- Design also traverses Serving toward consumers. Testing also follows
  incoming Flow and Triggering. Impact follows those dependencies both ways
  and includes Influence. Analysis focuses on motivation and strategy unless
  a viewpoint, audience or custom traversal replaces this focus.
- Association is excluded by default. Override the defaults with a nonempty
  allowlist such as `"traversal":{"Realization":{"direction":"incoming","maxDepth":2}}`.
  Directions are incoming, outgoing or both. Each rule limits total distance
  from a root, subject to the global depth limit.
- `viewpoint` accepts a viewpoint ID. Stakeholders and concerns match exact
  labels. When several viewpoints qualify, each traversed edge and both
  endpoint types must be permitted by at least one of them. The filter
  concerns the model, not the rules or source documents. Use
  `get_architecture_view` for a fixed membership list.
- `domains` and `aspects` accept uppercase classifications from
  `get_architecture_metamodel` and filter non-root nodes. A `plateauId`
  requires explicit direct aggregation or composition for every selected
  element, including roots. Query two plateaus separately to compare states.
  Membership says nothing about actual deployment. SDD rules are current
  workspace documents, not historical snapshots.
- `includeDerived: true` adds proven conclusions over delivered edges, with
  original evidence IDs. Coverage checks use the explicit graph only.
  Relationships targeting relationships are reported as unsupported when
  encountered. Existing inference limits still apply.

## Response and limits

Overview keeps roots and selected principles in full. Architecture adds
motivation details and matching solution glossary entries. Design adds
services, interfaces and scoped primary components. Implementation also
offers affected component references. Evidence adds ADR rationale,
consequences and measurement history. Other nodes are summaries until
expanded. A summary is a disclosure convention, not access control.

The revision hashes the resolved model, source mappings, selected SDD inputs
and scope. It is not a Git commit or an atomic snapshot of concurrent disk
edits. Requery after a revision mismatch. Detail and budget can change
between requests. A revision is not an authorization token.

`coverage: checks-passed` refers only to the configured checks. All tasks
look for a goal. Design, implementation and testing check for acceptance,
incoming realization and documented contracts. Impact checks observations.
Review open questions, missing decisions, omitted counts and unsupported
edges. A contract reference does not validate its contents. No tool reads
application code, runs production telemetry or guarantees task readiness.

`tokenBudget` defaults to 4,096 (128–100,000). The estimate is the compact
JSON text size in UTF-8 bytes divided by three, rounded up. It excludes
transport metadata and client formatting. Roots, applicable governance,
requested expansions and measurement results may exceed the soft budget.
Check `budgetExceeded` and `estimatedTokens`. Omitted nodes include up to ten
suggested IDs when space permits. Increase the budget or narrow the request
if necessary. Expansion returns a focused slice, not a second full briefing.

## Editing architecture from MCP

These tools default to preview. Inspect the result, then repeat with
`dryRun: false` to commit. Use a single writer during edits.

1. Call `add_spec_affected_repository` with `specId` and `repositoryId` before assigning
   a repository change. A component reference alone does not expand the assignment.
2. Call `map_repository_component` with `repositoryId`, `componentId` and
   `archimateType` for an existing catalog entry. For a new component pass
   `archimateType` to `upsert_repository_component`. This preserves local types
   such as `presentation`. Use ApplicationComponent only when the component
   represents an application structure in your architecture.
3. Read `get_architecture_context_for_spec` for exact projected IDs. Neither
   `dependsOn` nor membership in a spec determines an ArchiMate relationship.
4. Call `upsert_architecture_model` with complete definitions. Replace the two
   placeholder endpoints with actual IDs. Realization runs from the implementing
   component to the requirement.

```json
{
  "relationships": [
    {"id":"implements-panel","type":"Realization","source":"COMPONENT_ID","target":"REQUIREMENT_ID"}
  ],
  "dryRun": true
}
```

The same request can carry arrays of elements, viewpoints and views. Each
supplied entry replaces its inline definition by ID. Omitted entries remain.
The tool validates the resolved candidate, including modular sources, before
atomically replacing workspace.yaml. It may reformat YAML and remove comments.
Definitions owned by fragments must be edited in their source. Duplicate IDs
are rejected. Projected elements remain owned by the original SDD documents.

Run validate_workspace, validate_spec_consistency or validate_spec_repository_coverage
to check for missing repository scope, unmapped components and absence of explicit
links on affected components. An existing edge alone does not prove complete coverage.

Run `python3 scripts/check-mcp-session.py` after packaging to exercise persistent
stdio sessions and disposable workspace edits with both supported test versions.

## Strict task budgets (AC-18)

```json
{
  "task": "analysis",
  "specId": "SPEC-001",
  "requirementIds": ["FR-001"],
  "maxDepth": 1,
  "budgetMode": "strict",
  "tokenBudget": 1200,
  "includeGuidelines": "applicable",
  "includeChangeLog": "none",
  "includeArchitecture": true,
  "includeEvidence": false
}
```

The default remains `soft`. Strict mode checks the compact UTF-8 JSON text,
including counters and pagination metadata, and sends a single text payload.
The byte-based estimate can differ from a provider tokenizer. When mandatory
content cannot fit, use `estimatedMinimumBudget` from `insufficient_budget` or
narrow the scope. Treat this status as an incomplete response.

Strict mode scopes repository changes by requirement and filters unrelated
spec-linked decisions. `applicable` (strict default) checks explicit guideline
`relatedSpecs` plus repository, language and type filters. Unassigned global
rules still apply. `all` retains legacy repository matching. `none` excludes
guidelines explicitly. `architectureOnly: true` excludes governance, details
and evidence. Both exclusions mark coverage incomplete. Set
`includeArchitecture: false` for a governance briefing without the graph.
`includeEvidence: false` suppresses provenance, file references, ADR rationale
and measurements. Set `includeChangeLog: "all"` to request optional spec history.

For strict briefings and path listings repeat the same query with its returned
`revision` and `offset` set to `nextOffset`. Keep selectors and detail unchanged.
Set `pageSize` (1–500) to limit optional records. Merge pages by ID. Roots and
mandatory governance repeat on briefing pages. Optional elements, relationships,
details, measurements, provenance, derived facts and file references can arrive
on different pages. A repeated offset with `nextItemMinimumBudget` means the next
record needs more space. Raise the budget before retrying. Use `expand_context`
with an element ID and the original selection to inspect one element.
Spec write responses omit the full spec body. Read it explicitly if needed.

For changes spanning several documents see [workspace transactions](workspace-transactions.md).

## Beta 4 selection and progressive governance

`task` selects the job and its checks. `perspective` limits the traversal.
Use `business-to-technical` to follow incoming realizations from a requirement
during analysis. Strict architecture-only requests default to this perspective.
For the previous analysis behavior choose `auto`. Other options are `business`,
`technical`, `data`, `operational`, `impact` and `governance`. These are
ArchContext presets. Authored viewpoints, domain and audience filters still
apply. A preset cannot invent edges absent from the model.

For an initial small briefing on the example workspace try

```json
{
  "specId": "SPEC-001",
  "requirementIds": ["FR-001"],
  "task": "analysis",
  "perspective": "business-to-technical",
  "detail": "overview",
  "budgetMode": "strict",
  "tokenBudget": 1200,
  "includeEvidence": false,
  "governanceMode": "paged"
}
```

By default `governanceMode` is `complete`. Mandatory governance stays together.
When a strict response reports `insufficient_budget`, repeat with the suggested
minimum on the same revision. If it exceeds 100000, narrow the request.
The minimum covers the required content and continuation metadata. The next
optional record may require a larger budget.

Use `paged` only for an explicitly progressive strict briefing. It labels
coverage incomplete and exposes `governanceTotal`. Keep the same query,
including detail, and use the revision and offsets described above. Collect
**all** governance records before relying on the rules for implementation.
The offset counts all paged records, including graph records. Group repeated
spec fields by spec ID and concatenate list values. A single record is never
cut mid-text. Expansions still require complete governance. In strict overview
mode repository change details and open questions are individually expandable
through the detail pages.

The context revision hashes the selected graph, its provenance and relevant
inputs after traversal. A disconnected element does not invalidate a briefing.
New reachable edges or applicable rules do. Changes to selected documents,
the solution or the applicable viewpoint set can still invalidate a briefing.
Expansion also returns `entityRevision` for the individual element. Only
`workspaceRevision` is a valid precondition for writes.

### Rule-level applicability

This optional YAML extension belongs to ArchContext. Existing rules inherit
their guideline scope. Explicit non-inherited scopes override the family
filters. Combine selectors to narrow a rule. For example

```yaml
rules:
  - id: sensitive-data
    statement: Exclude credentials from logs.
    applicability:
      scope: global
      enforcement: mandatory
      repositoryTypes: [backend]
  - id: consent
    statement: Record consent before enabling this feature.
    applicability:
      scope: requirement
      specificationIds: [SPEC-001]
      requirementIds: [FR-001]
  - id: bind
    statement: Bind query parameters.
    applicability:
      scope: technology
      technologies: [SQL]
```

Supported scopes are inherit, global, repository, specification, requirement
and technology. Filters can also include repositoryIds and languages. Supply
`technologies` as explicit case-sensitive tags on the task query. If no tags
are supplied, keep potentially mandatory technology rules and report a
verification gap. Advisory rules use `enforcement: advisory` and appear in
optional details. Set `explainSelection: true` to include rule decisions and
edge exclusions encountered during traversal. Use the same switch on retries.
