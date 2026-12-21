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

## Beta 4 concurrency and diagnostics

Independent MCP processes acquire shared read locks for queries and snapshot
capture. Writers acquire an exclusive lock to compare and publish. A short
admission lock prevents incoming readers from overtaking a publisher that has
already entered the queue. Contention uses randomized backoff bounded by eight
seconds per acquisition. A reader that detects a pending journal reacquires
exclusive access for recovery. One server still serializes its own workspace
requests. This is snapshot consistency through cooperative file locks, with
no historical versions available during publication.

Preparation and journal serialization happen outside the publication lock.
Candidate validation still rebuilds a disposable index. On commit the live
SQLite index refreshes changed specifications and the repository catalog
when affected, in one SQL transaction with a revision stamp. Architecture
fragments have no SQL rows. A missing or mismatched stamp triggers a full
rebuild. The first transaction on an older workspace can therefore take longer.

Compare `indexRevision` with `workspaceRevision` from `get_workspace_format`.
An unknown stamp is possible after a legacy write or standalone import.
`get_server_info.performance` reports cumulative per-process counts and
microseconds for lock waits, shared/exclusive sections, validation, index
refresh and response serialization. Use deltas between samples.

### Reproducing the checks

1. Run `mvn clean package` on JDK 21. PublicationCrashTest starts disposable
   child JVMs, waits for a signal at five precise publication boundaries,
   kills the child and verifies rollback or completion, search and retries.
   The production JAR contains no crash controls.
2. Run `python3 scripts/check-mcp-session.py` for persistent stdio checks.
3. Run `python3 scripts/check-mcp-concurrency.py` for separate reader-only
   and mixed runs with 2, 3, 5 and 10 processes. Each uses 20 synchronized
   rounds. The script owns its temporary example workspace. It explicitly
   replans independent synthetic changes after revision conflicts, reporting
   replans separately. Its latencies include verification and replanning.
   Compare results on the same machine and workload before drawing conclusions.
