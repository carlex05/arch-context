package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceService.DIR;
import static dev.archcontext.service.WorkspaceState.hash;
import static java.nio.file.StandardOpenOption.*;

import dev.archcontext.util.Json;
import java.io.IOException;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.*;

/**
 * All MCP readers and writers cooperate on the same lock as startup migration. The durable receipt
 * is the commit point. Pending without receipt means undo.
 */
public final class WorkspaceTransactions {
  private final Path root, dir, log;
  private final Consumer<String> checkpoint;
  private static final String PENDING = "pending.json";

  private record Entry(String before, String after) {}

  private record Journal(
      String key,
      SortedMap<String, Entry> entries,
      String baseRevision,
      String candidateRevision) {}

  private final Map<String, LongAdder> timings = new ConcurrentHashMap<>();

  public void recordTime(String name, long start) {
    timings
        .computeIfAbsent(name + "Micros", k -> new LongAdder())
        .add((System.nanoTime() - start) / 1000);
    timings.computeIfAbsent(name + "Count", k -> new LongAdder()).increment();
  }

  public Map<String, Long> metrics() {
    var out = new TreeMap<String, Long>();
    timings.forEach((k, v) -> out.put(k, v.sum()));
    return out;
  }

  private record Receipt(String request, Map<String, Object> response) {}

  public WorkspaceTransactions(Path root) {
    this(root, event -> {});
  }

  WorkspaceTransactions(Path root, Consumer<String> checkpoint) {
    this.root = root.toAbsolutePath().normalize();
    dir = this.root.resolve(DIR);
    log = dir.resolve(".transactions");
    this.checkpoint = checkpoint;
  }

  private static void regular(Path path) throws IOException {
    if (Files.isSymbolicLink(path)) throw new IOException("Symbolic link rejected: " + path);
  }

  @FunctionalInterface
  private interface IORequest<T> {
    T get() throws IOException;
  }

  public <T> T locked(Supplier<T> request) {
    return lockedIO(request::get);
  }

  public <T> T read(Supplier<T> request) {
    return access(true, request::get);
  }

  private <T> T lockedIO(IORequest<T> request) {
    return access(false, request);
  }

  // Byte 0 is a turnstile. A waiting publisher keeps new readers from
  // repeatedly overtaking it. Byte 1 protects the committed snapshot.
  // Legacy whole-file locks also overlap both ranges.
  private FileLock acquire(FileChannel ch, long position, boolean shared, long deadline)
      throws IOException {
    int delay = 2;
    while (true) {
      var lock = ch.tryLock(position, 1, shared);
      if (lock != null) return lock;
      if (System.nanoTime() >= deadline)
        throw new IllegalArgumentException("WORKSPACE_BUSY: retry");
      try {
        Thread.sleep(ThreadLocalRandom.current().nextInt(1, delay + 1));
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalArgumentException("Interrupted waiting for workspace", e);
      }
      delay = Math.min(delay * 2, 40);
    }
  }

  private <T> T access(boolean shared, IORequest<T> request) {
    long start = System.nanoTime();
    long deadline = start + TimeUnit.SECONDS.toNanos(8);
    try {
      regular(dir);
      try (var channel =
          FileChannel.open(
              dir.resolve(".migration.lock"), READ, WRITE, CREATE, LinkOption.NOFOLLOW_LINKS)) {
        while (true) {
          FileLock data;
          try (var gate = acquire(channel, 0, false, deadline)) {
            data = acquire(channel, 1, shared, deadline);
          }
          try (data) {
            recordTime("lockWait", start);
            long acquired = System.nanoTime();
            String metric = shared ? "sharedLock" : "exclusiveLock";
            try {
              if (shared) {
                regular(log);
                if (Files.exists(log.resolve(PENDING), LinkOption.NOFOLLOW_LINKS)) {
                  shared = false;
                  continue;
                }
              } else recover();
              return request.get();
            } finally {
              recordTime(metric, acquired);
            }
          }
        }
      }
    } catch (OverlappingFileLockException e) {
      throw new IllegalArgumentException("WORKSPACE_BUSY: retry", e);
    } catch (IOException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
  }

  private WorkspaceState snapshot() throws IOException {
    var files = new TreeMap<String, String>();
    for (String name :
        List.of(
            "workspace.yaml",
            "solution.yaml",
            "repositories.yaml",
            "local.yaml",
            "specs",
            "adrs",
            "reviews",
            "guidelines",
            "architecture")) {
      Path base = dir.resolve(name);
      if (!Files.exists(base, LinkOption.NOFOLLOW_LINKS)) continue;
      try (var paths = Files.walk(base)) {
        for (Path path : paths.toList()) {
          regular(path);
          if (!Files.isDirectory(path) && WorkspaceFormatService.isYaml(path)) {
            if (!Files.isRegularFile(path)) throw new IOException("Non-regular source: " + path);
            files.put(dir.relativize(path).toString().replace('\\', '/'), Files.readString(path));
          }
        }
      }
    }
    return new WorkspaceState(files);
  }

  public Map<String, Object> architectureLocked(Map<String, Object> args) {
    try {
      return new ArchitectureWriter().upsertLocked(root, args);
    } catch (IOException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
  }

  public String indexRevision() {
    Path db = dir.resolve("archcontext.db");
    if (!Files.isRegularFile(db, LinkOption.NOFOLLOW_LINKS)) return "unknown";
    try (var connection = new dev.archcontext.storage.Database(db).connect();
        var statement = connection.createStatement();
        var rows = statement.executeQuery("SELECT revision FROM index_revision")) {
      return rows.next() ? rows.getString(1) : "unknown";
    } catch (java.sql.SQLException legacy) {
      return "unknown";
    }
  }

  public String revisionLocked() {
    try {
      return snapshot().revision();
    } catch (IOException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
  }

  public Map<String, Object> apply(Map<String, Object> args) {
    try {
      return execute(args);
    } catch (IOException e) {
      throw new IllegalArgumentException(e.getMessage(), e);
    }
  }

  private Map<String, Object> execute(Map<String, Object> args) throws IOException {
    if (!(args.get("expectedRevision") instanceof String expected)
        || !(args.get("transactionId") instanceof String id)
        || id.isBlank()
        || id.length() > 128
        || !(args.get("operations") instanceof List<?> ops)
        || ops.isEmpty()
        || ops.size() > 256
        || !(args.getOrDefault("dryRun", true) instanceof Boolean preview)
        || !Set.of("expectedRevision", "transactionId", "operations", "dryRun", "proposalHash")
            .containsAll(args.keySet()))
      throw new IllegalArgumentException(
          "Supply transactionId, expectedRevision, 1..256 operations and optional"
              + " dryRun/proposalHash");
    String key = hash(id);
    var ordered = ops.stream().map(WorkspaceState::canonical).toList();
    String request = hash(List.of(expected, ordered));
    Path receipt = log.resolve(key + ".json");
    var origins = new HashMap<String, String>();
    var before =
        access(
            true,
            () -> {
              var prior = replay(receipt, request, preview, args);
              if (prior != null) return new Base(null, prior);
              var state = snapshot();
              if (!expected.equals(state.revision()))
                throw new IllegalArgumentException("REVISION_CONFLICT: " + state.revision());
              new WorkspaceFormatService().read(root, origins);
              return new Base(state, null);
            });
    if (before.replay() != null) return before.replay();
    WorkspaceState base = before.state();
    var next = base.apply(ordered, Map.copyOf(origins));
    var diff = base.diff(next);
    String proposal = hash(List.of(request, diff));
    if (!proposal.equals(args.getOrDefault("proposalHash", proposal)))
      throw new IllegalArgumentException("PROPOSAL_MISMATCH");
    long validating = System.nanoTime();
    var validation = validate(next);
    recordTime("validation", validating);
    if (!validation.errors().isEmpty())
      throw new IllegalArgumentException(
          "INVALID_WORKSPACE: " + validation.errors().stream().limit(10).toList());
    Map<String, Object> response =
        Map.of(
            "status",
            preview ? "VALID" : "COMMITTED",
            "dryRun",
            preview,
            "transactionId",
            id,
            "workspaceRevision",
            preview ? expected : diff.candidateRevision(),
            "changes",
            diff,
            "proposalHash",
            proposal,
            "warningCount",
            validation.warnings().size());
    if (preview) return response;
    checkpoint.accept("validated");
    var entries = new TreeMap<String, Entry>();
    for (String file : diff.files()) {
      target(file);
      entries.put(file, new Entry(base.files().get(file), next.files().get(file)));
    }
    String journal = Json.write(new Journal(key, entries, expected, diff.candidateRevision()));
    if (!Json.MAPPER.readValue(journal, Journal.class).entries.equals(entries))
      throw new IOException("Journal verification failed");
    return lockedIO(
        () -> {
          var prior = replay(receipt, request, false, args);
          if (prior != null) return prior;
          if (!snapshot().equals(base))
            throw new IllegalArgumentException("REVISION_CONFLICT: refresh workspace");
          if (Files.notExists(log.resolve(".gitignore"))) {
            Files.createDirectories(log);
            replace(log.resolve(".gitignore"), "*\n");
            sync(dir);
          }
          replace(log.resolve(PENDING), journal);
          try {
            checkpoint.accept("prepared");
            for (var item : entries.entrySet()) {
              Path path = target(item.getKey());
              if (!Objects.equals(read(path), item.getValue().before))
                throw new IOException("Source changed during publication");
              replace(path, item.getValue().after);
              checkpoint.accept("published");
            }
            if (!snapshot().equals(next))
              throw new IOException("Workspace changed during publication");
            replace(receipt, Json.write(new Receipt(request, response)));
            checkpoint.accept("committed");
          } catch (IOException | RuntimeException e) {
            recover();
            throw e;
          }
          finishCommit(new Journal(key, entries, expected, diff.candidateRevision()), true);
          return response;
        });
  }

  private record Base(WorkspaceState state, Map<String, Object> replay) {}

  private Map<String, Object> replay(
      Path receipt, String request, boolean preview, Map<String, Object> args) throws IOException {
    regular(receipt);
    if (Files.exists(receipt)) {
      var prior = Json.MAPPER.readValue(receipt.toFile(), Receipt.class);
      if (!prior.request.equals(request)
          || preview
          || !Objects.equals(
              args.getOrDefault("proposalHash", prior.response.get("proposalHash")),
              prior.response.get("proposalHash")))
        throw new IllegalArgumentException("TRANSACTION_ID_REUSED");
      return prior.response;
    }
    return null;
  }

  private dev.archcontext.domain.Models.WriteValidation validate(WorkspaceState next)
      throws IOException {
    Path tmp = Files.createTempDirectory("archcontext-validation-");
    try {
      Path base = Files.createDirectory(tmp.resolve(DIR));
      for (var entry : next.files().entrySet()) {
        Path path = base.resolve(entry.getKey());
        Files.createDirectories(path.getParent());
        Files.writeString(path, entry.getValue(), CREATE_NEW);
      }
      var validator = new WorkspaceValidator();
      var ids = new HashSet<String>();
      for (var repo : new RepositoryService().list(tmp)) {
        var errors = validator.validateRepository(repo).errors();
        if (!errors.isEmpty()) throw new IllegalArgumentException(errors.toString());
        if (!ids.add(repo.id())) throw new IllegalArgumentException("Duplicate repository");
        var components = new HashSet<String>();
        var duties = new HashSet<String>();
        for (var c : repo.components())
          if (!TaskSources.present(c.id())
              || !components.add(c.id())
              || !TaskSources.present(c.name()))
            throw new IllegalArgumentException("Invalid component in " + repo.id());
        for (var r : repo.responsibilities())
          if (!TaskSources.present(r.id())
              || !duties.add(r.id())
              || !TaskSources.present(r.description()))
            throw new IllegalArgumentException("Invalid responsibility in " + repo.id());
      }
      var validation = validator.validateWorkspace(tmp, false);
      // Verify that the derived index is buildable before publishing any source.
      if (validation.errors().isEmpty()) {
        try {
          new ImportService().importWorkspace(tmp);
        } catch (IllegalStateException e) {
          throw new IOException("Candidate cannot be indexed: " + e.getMessage(), e);
        }
      }
      return validation;
    } finally {
      try (var paths = Files.walk(tmp)) {
        for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path);
      }
    }
  }

  private Path target(String name) throws IOException {
    Path path = dir.resolve(name).normalize();
    if (!path.startsWith(dir)
        || !WorkspaceFormatService.isYaml(path)
        || name.contains("..")
        || name.contains("\\")
        || name.contains(":")
        || !(name.equals("workspace.yaml")
            || name.equals("repositories.yaml")
            || name.startsWith("architecture/")
            || name.startsWith("specs/"))) throw new IOException("Unsafe journal path");
    for (Path p = path; !p.equals(dir); p = p.getParent()) regular(p);
    return path;
  }

  private static String read(Path path) throws IOException {
    return Files.exists(path) ? Files.readString(path) : null;
  }

  void recover() throws IOException {
    regular(log);
    Path pending = log.resolve(PENDING);
    regular(pending);
    if (!Files.exists(pending)) return;
    var journal = Json.MAPPER.readValue(pending.toFile(), Journal.class);
    if (!journal.key.matches("[0-9a-f]{64}")) throw new IOException("Invalid journal key");
    Path receipt = log.resolve(journal.key + ".json");
    regular(receipt);
    boolean committed = Files.isRegularFile(receipt);
    for (var item : journal.entries.entrySet()) {
      Path path = target(item.getKey());
      Entry entry = item.getValue();
      String current = read(path);
      String wanted = committed ? entry.after : entry.before;
      if (Objects.equals(current, wanted)) continue;
      if (!Objects.equals(current, committed ? entry.before : entry.after))
        throw new IOException("External modification during recovery: " + path);
      if (wanted == null) {
        Files.delete(path);
        sync(path.getParent());
      } else replace(path, wanted);
    }
    if (committed) {
      String current = snapshot().revision();
      if (!current.equals(journal.candidateRevision))
        journal = new Journal(journal.key, journal.entries, null, current);
    }
    finishCommit(journal, committed);
  }

  private void finishCommit(Journal journal, boolean committed) throws IOException {
    Path pending = log.resolve(PENDING);
    if (committed) {
      try {
        long started = System.nanoTime();
        String actual = journal.candidateRevision;
        if (actual == null) actual = snapshot().revision();
        boolean incremental =
            new ImportService()
                .refresh(root, journal.entries.keySet(), journal.baseRevision, actual);
        recordTime(incremental ? "incrementalIndex" : "fullIndex", started);
        checkpoint.accept("indexed");
      } catch (IllegalStateException e) {
        throw new IOException(
            "COMMITTED_INDEX_PENDING: retry with the same transactionId. " + e.getMessage(), e);
      }
    }
    Files.delete(pending);
    sync(log);
  }

  private static void replace(Path file, String text) throws IOException {
    Path parent = file.getParent();
    Files.createDirectories(parent);
    if (parent.getParent() != null) sync(parent.getParent());
    Path temp = Files.createTempFile(parent, ".workspace-", ".tmp");
    try {
      Files.writeString(temp, text);
      try (var c = FileChannel.open(temp, WRITE)) {
        c.force(true);
      }
      Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
      sync(parent);
    } finally {
      Files.deleteIfExists(temp);
    }
  }

  private static void sync(Path directory) throws IOException {
    if (java.io.File.separatorChar == '\\')
      return; // Windows does not expose directory fsync via NIO.
    try (var channel = FileChannel.open(directory, READ)) {
      channel.force(true);
    }
  }
}
