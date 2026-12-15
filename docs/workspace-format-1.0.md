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

## Initial semantic profile (not full C260 conformance)

The initial profile implements the concrete element vocabulary listed in Figure 6
of the [Business Architecture / ArchiMate Metamodel Alignment Guide (August 2026)](https://cdn.ymaws.com/www.businessarchitectureguild.org/resource/resmgr/whitepapers/baguild_archimate_metamodel_.pdf),
including the Common Domain and Implementation and Migration Domain, with explicit
Association links. Element names use PascalCase in the ArchContext representation.
This secondary reference is not a substitute for validating against C260 itself.
IDs are unique across elements and relationships, and link endpoints must exist.
Unsupported element/relationship types are rejected rather than being silently
downgraded. The complete normative relationship matrix, derivation,
multiplicities, junctions, viewpoints, and ArchiMate 4 exchange support remain
unimplemented. **This release must not be described as fully conformant or certified.**

Existing principles, spec business goals and active functional/non-functional
requirements are projected dynamically as Principle, Goal and Requirement.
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

- `get_workspace_format`: version metadata.
- `get_architecture_context_for_spec`: projected nodes for a spec and one-hop
  explicit associations, with provenance.
- `get_architecture_element_context`: one node and one-hop associations.
- `validate_workspace`: includes version and architecture model validation when a manifest exists.

The architecture manifest is not exposed as raw YAML to agents.
