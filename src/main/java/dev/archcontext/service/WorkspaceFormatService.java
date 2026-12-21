package dev.archcontext.service;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import com.fasterxml.jackson.core.JsonParser;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;

/** Workspace format version is independent of document schema, application and metamodel versions. */
public final class WorkspaceFormatService {
  public static final String MANIFEST = "workspace.yaml";
  public static final String FORMAT = "1.0";
  public static final String LEGACY = "0.1";
  public static final String METAMODEL = "ArchiMate";
  public static final String METAMODEL_VERSION = "4";
  public static final String BACKUPS = ".migration-backups";
  private static final String LOCK = ".migration.lock";

  static final ObjectMapper YAML = new ObjectMapper(new YAMLFactory())
      .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
      .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
      .enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

  public record Profile(String id, String baseType, Map<String,String> attributes) {}
  public record Observation(String date, java.math.BigDecimal value, String evidence) {}
  public record Impact(String id, String requirementId, String goalId, String metric, String unit,
                       java.math.BigDecimal baseline, java.math.BigDecimal target,
                       List<Observation> observations, String specId, String implementation) {}
  public record Element(String id, String type, String name, String documentation,
                        String profile, Map<String,Object> attributes) {
    public Element(String id,String type,String name,String documentation) {
      this(id,type,name,documentation,null,Map.of());
    }
    public Element { attributes = attributes==null ? Map.of() : attributes; }
  }
  public record Relationship(String id, String type, String source, String target,
      String sourceMultiplicity, String targetMultiplicity) {
    public Relationship(String id, String type, String source, String target) {
      this(id, type, source, target, null, null);
    }
  }
  public record Bounds(int x, int y, int width, int height) {}
  public record View(String id, String viewpoint, List<String> elements, List<String> relationships,
                     String name, Map<String,Bounds> layout) {
    public View(String id,String viewpoint,List<String> elements,List<String> relationships) {
      this(id,viewpoint,elements,relationships,null,null);
    }
    public View {
      if (name==null) name=id;
      if (layout==null) layout=Map.of();
    }
  }
  public record Viewpoint(String id, String name, List<String> stakeholders, List<String> concerns,
                          List<String> elementTypes, List<String> relationshipTypes,
                          Map<String,List<String>> stakeholdersByConcern,
                          List<String> purposes, List<String> content) {
    public Viewpoint(String id,String name,List<String> stakeholders,List<String> concerns,
                     List<String> elementTypes,List<String> relationshipTypes) {
      this(id,name,stakeholders,concerns,elementTypes,relationshipTypes,null,null,null);
    }
    public Viewpoint {
      if (stakeholdersByConcern==null) stakeholdersByConcern=Map.of();
      if (purposes==null) purposes=List.of();
      if (content==null) content=List.of();
    }
  }
  public record Architecture(List<Element> elements, List<Relationship> relationships,
                             List<Viewpoint> viewpoints, List<View> views,
                             List<String> sources, List<Profile> profiles, List<Impact> impacts) {
    public Architecture(List<Element> elements,List<Relationship> relationships,
                        List<Viewpoint> viewpoints,List<View> views) {
      this(elements,relationships,viewpoints,views,List.of(),List.of(),List.of());
    }
    public Architecture {
      sources = sources==null ? List.of() : sources;
      profiles = profiles==null ? List.of() : profiles;
      impacts = impacts==null ? List.of() : impacts;
      viewpoints = viewpoints == null ? List.of() : viewpoints;
      views = views == null ? List.of() : views;
    }
    public Architecture(List<Element> elements, List<Relationship> relationships) {
      this(elements, relationships, List.of(), List.of());
    }
  }
  public record Manifest(String formatVersion, String metamodel, String metamodelVersion,
                         Architecture architecture) {}

  public static Manifest emptyManifest() {
    return new Manifest(FORMAT, METAMODEL, METAMODEL_VERSION,
        new Architecture(List.of(), List.of()));
  }

  public String detect(Path root) throws IOException {
    Path file = root.resolve(WorkspaceService.DIR).resolve(MANIFEST);
    if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) return LEGACY;
    return read(root).formatVersion();
  }

  public Manifest read(Path root) throws IOException {
    return read(root,null);
  }

  Manifest read(Path root,Map<String,String> origins) throws IOException {
    Path file = root.resolve(WorkspaceService.DIR).resolve(MANIFEST);
    if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Missing or non-regular workspace manifest: " + file);
    Manifest manifest = YAML.readValue(file.toFile(), Manifest.class);
    validate(manifest);
    return ArchitectureSources.resolve(file.getParent(),manifest,origins);
  }

  /** New workspaces are initialized directly in 1.0; existing workspaces migrate at startup. */
  public void initializeNew(Path root) throws IOException {
    Path dir = root.resolve(WorkspaceService.DIR);
    Manifest manifest = emptyManifest();
    new ArchitectureContextService().validate(root, manifest);
    publish(dir, manifest);
  }

  /**
   * Migrate only once. Original source documents remain byte-for-byte unchanged as SDD
   * extensions. They are projected to typed ArchiMate elements at query time.
   * The manifest is the atomic commit point; no legacy files are rewritten.
   */
  public void migrateOnStartup(Path root) throws IOException {
    Path dir = root.resolve(WorkspaceService.DIR).toAbsolutePath().normalize();
    if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Missing or non-regular workspace directory: " + dir);
    Path lock = dir.resolve(LOCK);
    try (FileChannel channel = FileChannel.open(lock, StandardOpenOption.CREATE,
             StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
         FileLock ignored = channel.lock()) {
      new WorkspaceTransactions(root).recover();
      if (Files.exists(dir.resolve(MANIFEST), LinkOption.NOFOLLOW_LINKS)) {
        new ArchitectureContextService().validate(root, read(root));
        return;
      }

      Path backups = dir.resolve(BACKUPS);
      Files.createDirectories(backups);
      if (!Files.isDirectory(backups, LinkOption.NOFOLLOW_LINKS))
        throw new IOException("Backup location must be a regular directory: " + backups);
      Path backup = Files.createTempDirectory(backups, "0.1-to-1.0-");
      Files.writeString(backup.resolve(".gitignore"), "*\n", StandardOpenOption.CREATE_NEW);
      // A completion marker differentiates an interrupted copy from a valid backup.
      Path snapshot = backup.resolve("snapshot");
      Files.createDirectory(snapshot);
      copySnapshot(dir, snapshot);
      Files.writeString(backup.resolve("COMPLETE"), "ArchContext format 0.1\n",
          StandardOpenOption.CREATE_NEW);
      System.err.println("ArchContext format 0.1 backup: " + snapshot);

      // Validate before writing the version marker. No changes to legacy data on failure.
      ignoreMigrationFiles(dir);
      validateLegacyDocuments(dir);
      Manifest manifest = emptyManifest();
      new ArchitectureContextService().validate(root, manifest);
      publish(dir, manifest);
      System.err.println("ArchContext workspace migrated to format 1.0 (ArchiMate 4).");
    }
  }

  private static void validateLegacyDocuments(Path dir) throws IOException {
    List<Path> files = new ArrayList<>();
    for (String name : List.of("solution.yaml", "repositories.yaml", "local.yaml")) {
      Path file = dir.resolve(name);
      if (Files.exists(file)) files.add(file);
    }
    for (String directory : List.of("specs", "adrs", "guidelines", "reviews")) {
      Path subdir = dir.resolve(directory);
      if (Files.isDirectory(subdir)) {
        try (var stream = Files.list(subdir)) {
          files.addAll(stream.filter(WorkspaceFormatService::isYaml).sorted().toList());
        }
      }
    }
    for (Path file : files) {
      JsonNode doc = YAML.readTree(file.toFile());
      if (doc == null || !doc.isObject())
        throw new IOException("Expected a YAML mapping: " + file);
      JsonNode version = doc.get("schemaVersion");
      if (version != null && !Set.of("0.1", "1.0", "1.1").contains(version.asText()))
        throw new IOException("Unsupported legacy document schemaVersion: " + file);
      // Verify the existing loader can deserialize all old source documents.
      new dev.archcontext.yaml.YamlMapper().read(file);
    }
  }

  static boolean isYaml(Path path) {
    String name = path.getFileName().toString();
    return name.endsWith(".yaml") || name.endsWith(".yml");
  }

  static void ignoreMigrationFiles(Path dir) throws IOException {
    Path file = dir.resolve(".gitignore");
    Set<String> lines = new LinkedHashSet<>();
    if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
      if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
        throw new IOException("Non-regular .gitignore: " + file);
      lines.addAll(Files.readAllLines(file));
    }
    lines.add(BACKUPS + "/");
    lines.add(LOCK);
    lines.add(".workspace-*.tmp");
    lines.add(".transactions/");
    Path staging = Files.createTempFile(dir, ".workspace-", ".tmp");
    try {
      Files.writeString(staging, String.join("\n", lines) + "\n");
      Files.move(staging, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    } finally {
      Files.deleteIfExists(staging);
    }
  }

  private static void copySnapshot(Path dir, Path snapshot) throws IOException {
    Files.walkFileTree(dir, new SimpleFileVisitor<>() {
      @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attrs)
          throws IOException {
        if (path.equals(dir.resolve(BACKUPS))) return FileVisitResult.SKIP_SUBTREE;
        if (!path.equals(dir)) Files.createDirectory(snapshot.resolve(dir.relativize(path)));
        return FileVisitResult.CONTINUE;
      }
      @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attrs)
          throws IOException {
        if (path.equals(dir.resolve(LOCK))) return FileVisitResult.CONTINUE;
        if (!attrs.isRegularFile())
          throw new IOException("Refusing to migrate non-regular file: " + path);
        Files.copy(path, snapshot.resolve(dir.relativize(path)), StandardCopyOption.COPY_ATTRIBUTES);
        return FileVisitResult.CONTINUE;
      }
    });
  }

  private static void publish(Path dir, Manifest manifest) throws IOException {
    Path target = dir.resolve(MANIFEST);
    if (Files.exists(target, LinkOption.NOFOLLOW_LINKS))
      throw new IOException("Workspace manifest already exists: " + target);
    Path staging = Files.createTempFile(dir, ".workspace-", ".tmp");
    try {
      YAML.writeValue(staging.toFile(), manifest);
      validate(YAML.readValue(staging.toFile(), Manifest.class));
      try (FileChannel channel = FileChannel.open(staging, StandardOpenOption.WRITE)) {
        channel.force(true);
      }
      // Never downgrade to a non-atomic move: unsupported filesystems must fail safely.
      Files.move(staging, target, StandardCopyOption.ATOMIC_MOVE);
    } finally {
      Files.deleteIfExists(staging);
    }
  }

  private static void validate(Manifest manifest) throws IOException {
    if (manifest == null || !FORMAT.equals(manifest.formatVersion()))
      throw new IOException("Unsupported workspace formatVersion; expected " + FORMAT);
    if (!METAMODEL.equals(manifest.metamodel())
        || !METAMODEL_VERSION.equals(manifest.metamodelVersion()))
      throw new IOException("Unsupported metamodel; expected ArchiMate 4 (C260)");
    if (manifest.architecture() == null || manifest.architecture().elements() == null
        || manifest.architecture().relationships() == null)
      throw new IOException("Manifest must contain architecture.elements and architecture.relationships");
  }
}
