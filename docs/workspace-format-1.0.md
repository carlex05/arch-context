# ArchContext workspace format 1.0

## Version contract

The workspace manifest is `.archcontext/workspace.yaml`. Its `formatVersion`
is independent of the JAR version, SQLite migrations and the historic per-document
`schemaVersion` (0.1, 1.0 or 1.1). A workspace without a manifest is **0.1**.
A manifest with an unsupported version or metamodel is rejected, never downgraded.
New workspaces start at 1.0. The normative target is **ArchiMate 4, The Open Group
C260**, published 27 April 2026:
<https://publications.opengroup.org/c260>.

```yaml
formatVersion: "1.0"
metamodel: ArchiMate
metamodelVersion: "4"
architecture:
  elements:
    - id: loyalty-management
      type: Capability
      name: Loyalty management
      documentation: Manage customer loyalty benefits.
  relationships: []
```

This YAML is an ArchContext representation, not an Open Group exchange format.
The existing solution, repository, spec, ADR, guideline and review YAML documents
are retained as ArchContext SDD extension records. Their legacy schemaVersion
values remain unchanged; their data is not reclassified or discarded.

## Semantic profile and verification boundary

There are 42 element types, plus AndJunction and OrJunction. Use PascalCase.
The [loyalty example](../examples/architecture-views/.archcontext/workspace.yaml)
connects a requirement to an outcome and a business goal. A view selects explicit
element and relationship IDs. Its viewpoint states stakeholders, concerns and
permitted concept types. IDs are unique across elements and relationships.
A relationship needs both endpoints in the view. A view may include a name and a layout
keyed by element ID, for example `layout: {credit: {x: 30, y: 30, width: 170, height: 70}}`.
The name defaults to the view ID. Layout is optional and has no bearing on inference.

Describe the decision a view supports before selecting concepts. For example,
use a viewpoint to show which requirements contribute to customer retention.
Use `stakeholdersByConcern` to distinguish who needs to see each issue.

```yaml
stakeholders: [Product, Operations]
concerns: [Retention, Processing time]
stakeholdersByConcern:
  Retention: [Product]
  Processing time: [Product, Operations]
purposes: [Deciding, Informing]
content: [Coherence]
```

An omitted audience defaults to all listed stakeholders. An explicit empty list
means none. The AMEFF adapter accepts Designing, Deciding and Informing as
purposes and Details, Coherence and Overview as content classifications.

The validator distinguishes direct, derived-only and forbidden combinations for
Composition, Aggregation, Assignment, Realization, Serving, Access, Influence,
Association, Triggering, Flow and Specialization. Only direct relationships can
be authored. A link can itself be referenced by ID where the table allows it.
The optional sourceMultiplicity and targetMultiplicity accept quoted positive
integers, "*", "0..1", "1..*" or increasing ranges. Junctions need homogeneous
incoming and outgoing links. Their terminal pairs must be legal directly.
Do not place multiplicities on junction ends.

Derivation combines pairs of links between ordinary elements in a named view.
The engine iterates proven links to a bounded fixed point (default eight original
edges, allowed 2–32). It returns one proof per conclusion, identified by original
relationship IDs and the last rule. Potential results never become premises.
Results never modify the graph. Inference excludes junctions and links to links.
Very large searches fail with a request for a narrower view (5,000 facts or
500,000 incident pairs per round). No full C260 conformance or certification claim.

### Sources and reproducibility

The provisional permission data and Java inference logic adapt Kalin Maldzhanski's
Linked.Archi [relationship tables](https://meta.linked.archi/archimate4/relationship-tables/ontology.ttl)
and [derivation rules](https://meta.linked.archi/archimate4/derivation/ontology.ttl)
under [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/). The table was
converted from Turtle into a whitespace-delimited lookup with wildcard targets.
Run `python3 scripts/archimate-matrix.py ontology.ttl` on the pinned relationship
tables download and compare stdout with `src/main/resources/archimate/permissions.txt`.
The parser checks its source digest. It does not retrieve the data at runtime.
The Java rules use the model's declared types instead of RDF subclass reasoning.
These independent resources are not endorsed by The Open Group. ArchiMate is a
registered trademark of The Open Group. The Open Group retains its rights to C260.
The 42 by 42 ordinary-element grid was checked independently against the C260
evaluation copy, B.5, printed pages 140–145. Source types run across columns.
The image comparison grouped matching glyphs, then visually checked ambiguous
cells. No discrepancy was found for the ten symbols, with the shared aggregation
and composition symbol expanded into two flags. A regression test hashes the
19,404 ordered combinations (source, target, relationship, D/I/X, LF in UTF-8,
sorted by source, target and relationship). This does not independently establish
all contextual restrictions, relationship-to-relationship rules or graphics.
The registry classification also draws on the [Linked.Archi ontology](https://meta.linked.archi/archimate4/onto/)
by Kalin Maldzhanski, CC BY 4.0, adapted into Java enums.

### Exchange

Run with the packaged CLI. Each output must be a new file.

```sh
archcontext model-export --root examples/architecture-views --output graph.yaml
archcontext model-export --root examples/architecture-views --ameff --output model.xml
archcontext model-import --input model.xml --output candidate.yaml
```

The native YAML snapshot materializes projected elements and retains the graph,
multiplicities, viewpoints and views. Use it as a standalone graph. Do not copy
it over a live manifest with the same SDD sources, which would duplicate IDs.
It is not a backup of the SDD documents or provenance. Import produces a standalone
candidate manifest for review and never merges into an existing workspace.

### XML interoperability

The AMEFF 3.1 adapter implements a subset of C19C, including model exchange
(C19CA), viewpoint definitions (C19CB) and flat diagrams. The YAML vocabulary
remains ArchiMate 4. XML carries shared concept IDs and types, single plain
names, element documentation, unadorned edges, concerns with audiences,
viewpoint classifications and allowed types. Diagrams require a viewpointRef
and one node per displayed element. Node positions and sizes survive import.
Export places nodes without coordinates on a grid. Visual IDs are generated.
The outer model ID and name are transport metadata and are regenerated.
Audience order and redundant overrides may be normalized.

### AC-21 — project an ArchiMate 4 workspace for Archi

Use globally unique XML identifiers. The default strict export accepts only
shared concepts and requires every stakeholder to belong to a concern. For
the explicit AMEFF 3.1 projection, run the report first.

```sh
archcontext model-export --root ./workspace --ameff --compatibility-report
archcontext model-export --root ./workspace --ameff --compatibility auto --output architecture.xml
```

The report is JSON on stdout. Exit code 0 means ready, 2 means unresolved
projection issues, and 1 indicates an execution or validation failure.
Report mode never creates an XML file. Auto export checks the complete
projection and reads the XML back before creating a new file. Existing
files are never replaced. A model without views will have no diagrams.

The adapter uses Assignment from layer-specific active elements and Access
to typed objects as evidence. Assignment, composition, aggregation,
specialization and realization between common concepts propagate that
evidence in both directions. These are translation heuristics. Review the
decisions, especially when behavior crosses layers. Names and IDs never
decide the layer. Conflicting or absent evidence requires a human choice.
Function, Service, Event, Process and Collaboration have Business,
Application and Technology alternatives. Role only supports BusinessRole.
A non-business role requires semantic review before choosing that mapping.

Add `--mappings mappings.yaml` to the report or auto command for explicit
choices. Unrecognized IDs, mismatched type families and unknown targets
are rejected. An override takes precedence over graph evidence.

```yaml
target: AMEFF-3.1
mappings:
  read-orders: ApplicationFunction
```

Import reverses layer-specific types to their common ArchiMate 4 types.
Keep the mapping file for future exports. Allowed element types in a
viewpoint expand to all supported layer equivalents. Some tools ignore
custom viewpoints. Profiles, attributes, impact measurements, multiplicities
and unrepresentable viewpoint classifications or audiences travel as JSON
in the string model property `ArchContext.extensions.v1`. Treat this XML
as sensitive if the model contains internal metrics or evidence. Removing
the property loses those extensions. The importer supports the ArchContext
subset. Third-party additions such as nested nodes, styles, other properties,
localized labels and organization folders may prevent reimport.

The MCP tools `get_exchange_compatibility` and `export_archimate_model`
accept an optional inline YAML string in `mappings`. The latter returns
`report` and `xml` (null if blocked). `validate_archimate_exchange` and
`import_archimate_model` take inline `xml`. Import returns a manifest for
review. All four tools are read-only. Set `ARCHCONTEXT_AMEFF_SCHEMA_DIR`
on the MCP server to enable local XSD validation. Check `schemaValidated`
separately from projection readiness.

For offline validation add `--schema-dir /path/to/schemas` to either XML command.
Provide trusted copies of archimate3_Model.xsd, archimate3_View.xsd,
archimate3_Diagram.xsd (3.1) and the W3C xml.xsd in that directory. The diagram
schema includes the other two. Validation runs before output creation and
does not fetch dependencies from XML URLs. Without this flag the adapter checks
its supported subset and ArchiMate 4 rules only. XSD validity alone cannot
guarantee equivalent semantics or acceptance by specific desktop tools.

Existing principles, spec business goals and active functional/non-functional
requirements are projected dynamically as Principle, Goal and Requirement.
Repository components with an explicit archimateType or a matching native type also project
into the graph. Specs reference those components through affectedComponents.
Their IDs are deterministic from the original identifiers; source provenance
is returned separately. Source documents remain authoritative for these
projected elements, so edits do not create stale duplicate graph nodes.
No inferred realization, constraints, or repository-to-component equivalence
is asserted. In particular Constraint is not an ArchiMate 4 element.
Other SDD data remains available through the existing tools.

## Startup migration and recovery

Stop other ArchContext processes and writers before migration. On starting
`archcontext mcp` against an imported 0.1 workspace:

1. Acquire a workspace migration file lock.
2. Copy the complete existing workspace (including the old SQLite index,
   local configuration and unknown files) into
   `.archcontext/.migration-backups/0.1-to-1.0-*/snapshot/`. Never recurse
   into backups or follow symbolic links. The backup has a sibling COMPLETE
   marker only after copying succeeds. Keep backups private and out of Git.
3. Validate legacy YAML and the initial projected architectural model.
4. Commit the new manifest by moving a validated, flushed temporary file
   atomically into place. Original YAML and SQLite data are unchanged.
   Only local migration bookkeeping and ignore entries are added.
5. Subsequent startups validate the manifest and skip migration.

If validation fails, MCP does not start, no format version is committed, and the
backup is retained. Fix the source and retry. To revert after successful migration,
stop all writers, move the current workspace aside, and copy a completed snapshot
back to the original `.archcontext` path. The database is a derived index;
use `archcontext import` to rebuild it if necessary. Do not copy a live SQLite DB:
old processes must be stopped before migration.

MCP startup still requires an existing imported SQLite index, as before.
All migration diagnostics go to stderr, preserving JSON-RPC on stdout.

## MCP

- `get_architecture_view` and `derive_architecture_relationships`: pass a viewId.
- `get_workspace_format`: version metadata.
- `get_architecture_context_for_spec`: projected nodes for a spec and one-hop
  explicit relationships, with provenance.
- `get_architecture_element_context`: one node and one-hop relationships.
- `validate_workspace`: includes version and architecture model validation when a manifest exists.

The architecture manifest is not exposed as raw YAML to agents.


## Splitting a workspace and tracking results

See the [modular loyalty example](../examples/loyalty/.archcontext/workspace.yaml).
The manifest retains its existing format. Set architecture.sources to a list of
explicit local YAML paths under architecture/ or patterns ending in /**/*.yaml.
Keep elements and relationships as empty arrays if all concepts live in fragments.
Each fragment contains architecture fields directly. Fragments can omit empty
sections and cannot include more sources. Resolve references after loading all
files in sorted order. Duplicates, symbolic links and paths outside architecture/
are rejected. An undeclared file has no effect. YAML export flattens the graph.

Element profiles declare a base type and optional fields of type string, number
or boolean. A profiled node must keep that exact base type, so the relationship
matrix still applies. These are ArchContext extensions. Relationship profiles
and general customization rules are not implemented.

Impacts refer to one Requirement and one Goal by ID. Baseline, target and
observations share a metric and unit. Observations require increasing ISO dates,
numeric values and evidence references. Optional specId and implementation are
external references, not verified claims. The example uses fictional data.
The service never concludes that a release caused an observation.

- get_architecture_metamodel lists domains, aspects, connectors and links.
- get_change_impact explores explicit neighbors in both directions (maxDepth 0–8).
- get_business_impact reads measurement records by elementId.
- derive_architecture_relationships accepts viewId, maxDepth and includePotential.
- compliance --standard archimate --version 4 --root examples/loyalty prints JSON.
  Add --report with a fresh file path to save it. Exit 1 indicates an invalid
  architecture workspace. --require-conformance exits 2 for a valid workspace
  until full conformance is verified. This is separate from application --version.

The repository itself is an ArchContext workspace. Its five SPEC-AM4 documents
describe the development contract. Use import --root . before starting MCP.
