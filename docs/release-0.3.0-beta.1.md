ArchContext 0.3.0-beta.1 includes the ArchiMate 4 profile and the task context engine from PR #2.

### Try it with Java 21

Download the executable JAR and its SHA-256 file. From the download directory run

```sh
java -jar archcontext-0.3.0-beta.1.jar --version
java -jar archcontext-0.3.0-beta.1.jar --help
```

Check the digest with `sha256sum -c archcontext-0.3.0-beta.1.jar.sha256` or compare the checksum using `Get-FileHash .\archcontext-0.3.0-beta.1.jar -Algorithm SHA256` in PowerShell.

### Changes

- Select task context across requirements, explain evidence paths, expand against a revision, check gaps and review business impact.
- Model architecture in modular YAML with typed relationships, viewpoints, views and bounded derivations.
- Exchange a shared AMEFF 3.1 subset including flat diagrams and optional offline schema validation.

### Before upgrading

Test on a workspace copy and stop concurrent writers. MCP startup treats a missing workspace manifest as format 0.1, creates a snapshot under `.archcontext/.migration-backups/` and publishes format 1.0. Keep the snapshot when rolling back.

This beta has partial ArchiMate 4 and XML coverage. Context budgets are estimates and mandatory rules may exceed them. See the [task guide](https://github.com/carlex05/arch-context/blob/v0.3.0-beta.1/docs/task-context.md) and [migration guide](https://github.com/carlex05/arch-context/blob/v0.3.0-beta.1/docs/workspace-format-1.0.md).
