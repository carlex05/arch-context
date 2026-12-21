# Atomic workspace changes (AC-19)

Use `get_workspace_format` with `{}` to obtain `workspaceRevision`. It fingerprints
the relative paths and UTF-8 content of workspace YAML, including local overrides,
the catalog, solution, specs, decisions, reviews, guidelines and architecture
fragments. SQLite, backups, locks and receipts are excluded. The format stays
at 1.0. A task's `revision` identifies a different, scoped selection.

## Preview and commit

Send this example to `apply_workspace_changes` after substituting the current
revision and choosing a fresh transaction ID.

```json
{
  "expectedRevision": "<workspaceRevision>",
  "transactionId": "refund-2026-001",
  "dryRun": true,
  "operations": [
    {
      "operation": "upsertRepository",
      "repository": {"id":"refund-api","name":"Refund API","language":"java","type":"backend"}
    },
    {
      "operation": "upsertComponent",
      "repositoryId": "refund-api",
      "component": {"id":"processor","name":"Processor","type":"service","archimateType":"ApplicationComponent"}
    },
    {
      "operation": "upsertElement",
      "element": {"id":"refund-goal","type":"Goal","name":"Reduce manual refunds"}
    }
  ]
}
```

Preview is the default. Inspect `changes.files`, the base and candidate revisions,
and `warningCount`. A valid preview returns `VALID`. To confirm exactly that
candidate, repeat the request with `dryRun: false` and add the returned
`proposalHash`. The hash is optional. A mismatch fails before publication.
A successful commit returns `COMMITTED` and the resulting workspace revision.

Supply 1–256 ordered operations. Each object is a **complete replacement**
by ID, including any nested collections. Omitted children of a replaced parent
are removed. Use child operations for focused changes. Put parents first.
Duplicate writes to the same target are rejected. No implicit deletions of
unrelated top-level definitions or automatic conflict merges are performed.

| Operation | Object field | Parent or storage |
|---|---|---|
| upsertRepository | repository | repositories.yaml |
| upsertComponent | component | repositoryId |
| upsertResponsibility | responsibility | repositoryId |
| upsertSpec | spec | Existing spec file or specs/ID.yaml |
| upsertRequirement | requirement | specId, functional requirement |
| upsertElement | element | Authored ArchiMate element |
| upsertRelationship | relationship | Explicit edge with source and target IDs |
| upsertViewpoint | viewpoint | Authored viewpoint |
| upsertView | view | Authored view |

Use the same fields as the corresponding YAML object. Existing graph objects
retain their source fragment. New ones go in workspace.yaml. Edit projected
requirements and components through their owning spec or catalog. Rewritten
documents may lose comments and formatting. Legacy MCP tools retain their
individual write semantics. Use this batch tool for cross-file atomicity.

## Failure and concurrency

- On `WORKSPACE_BUSY`, retry later. On `REVISION_CONFLICT`, refresh the model,
  reconsider the change and preview again. Never replace the revision blindly.
- After an uncertain timeout retry the same commit with the original ID, revision,
  operations and optional proposal hash. The receipt is checked before the revision.
  Reusing a committed ID for another request fails with `TRANSACTION_ID_REUSED`.
  Receipts persist locally in .archcontext/.transactions until removed. They
  are excluded from Git. Keep them for as long as retries are possible.
- A session serializes its own requests. Processes sharing the workspace use
  .migration.lock during reads, snapshot capture and publication. Pure transforms
  and validation of a private candidate run outside the process-wide file lock.
  Validation uses the resolved model, workspace checks and a disposable SQLite
  import. Its cost scales with workspace size.
- Publication checks the original snapshot again, writes a durable pending
  journal containing old and new contents, replaces each file atomically and
  publishes the receipt. Startup and the next locked access undo uncommitted
  changes or finish a committed transaction and rebuild SQLite. An unexpected
  third version of a file stops recovery to protect external edits. Preserve the
  journal while investigating. For `COMMITTED_INDEX_PENDING`, correct the index
  problem and retry the identical commit.
- Isolation covers cooperating MCP sessions on a local filesystem with file
  locks and atomic rename. Keep external editors, CLI writes and Git operations
  out of the publication window. Direct readers may observe intermediate files.
  Windows NIO lacks directory fsync here. Process interruption tests do not
  establish power-loss durability on every filesystem.
