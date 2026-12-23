package dev.archcontext.cli;

import dev.archcontext.BuildInfo;
import dev.archcontext.domain.Models.*;
import dev.archcontext.mcp.ArchContextMcpServer;
import dev.archcontext.service.*;
import dev.archcontext.storage.Database;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.Callable;
import picocli.CommandLine;
import picocli.CommandLine.*;

@Command(
    name = "archcontext",
    mixinStandardHelpOptions = true,
    versionProvider = ArchContextCli.VersionProvider.class,
    description = "Local architecture-context MCP server",
    subcommands = {
      ArchContextCli.Init.class,
      ArchContextCli.Repo.class,
      ArchContextCli.ImportCmd.class,
      ArchContextCli.ExportCmd.class,
      ArchContextCli.ModelExport.class,
      ArchContextCli.ModelImport.class,
      ArchContextCli.Doctor.class,
      ArchContextCli.Compliance.class,
      ArchContextCli.Mcp.class
    })
public class ArchContextCli implements Callable<Integer> {
  public static void main(String[] args) {
    System.exit(new CommandLine(new ArchContextCli()).execute(args));
  }

  public Integer call() {
    new CommandLine(this).usage(System.err);
    return 0;
  }

  static Path root() {
    return Path.of("").toAbsolutePath().normalize();
  }

  static Path resolveRoot(Path root) {
    return root == null ? root() : root.toAbsolutePath().normalize();
  }

  static class VersionProvider implements IVersionProvider {
    @Override
    public String[] getVersion() {
      BuildInfo info = BuildInfo.current();
      return new String[] {
        "archcontext "
            + info.displayVersion()
            + " (built "
            + info.buildTimestamp()
            + ")"
      };
    }
  }

  @Command(name = "init", description = "Create .archcontext YAML source tree")
  static class Init implements Callable<Integer> {
    @Option(names = "--root", description = "ArchContext workspace root")
    Path workspaceRoot;

    public Integer call() throws Exception {
      new WorkspaceService().init(resolveRoot(workspaceRoot));
      System.err.println("Initialized .archcontext");
      return 0;
    }
  }

  @Command(
      name = "repo",
      description = "Manage repositories",
      subcommands = {RepoAdd.class, RepoList.class})
  static class Repo implements Callable<Integer> {
    public Integer call() {
      return 0;
    }
  }

  @Command(name = "add", description = "Add repository")
  static class RepoAdd implements Callable<Integer> {
    @Parameters(index = "0")
    Path path;

    @Option(names = "--id", required = true)
    String id;

    @Option(names = "--name")
    String name;

    @Option(names = "--type")
    String type;

    @Option(names = "--language")
    String language;

    @Option(names = "--bounded-context")
    String boundedContext;

    @Option(names = "--description")
    String description;

    @Option(names = "--strict")
    boolean strict;

    public Integer call() throws Exception {
      Path p = path.toAbsolutePath().normalize();
      if (!Files.exists(p)) {
        String m = "Repository path does not exist: " + p;
        if (strict) throw new IllegalArgumentException(m);
        System.err.println("WARN: " + m);
      } else if (!Files.isDirectory(p.resolve(".git"))) {
        String m = "Path does not contain a .git directory: " + p;
        if (strict) throw new IllegalArgumentException(m);
        System.err.println("WARN: " + m);
      }
      new RepositoryService()
          .add(
              root(),
              new RepositoryDefinition(
                  id,
                  name == null ? id : name,
                  path.toString(),
                  type,
                  language,
                  boundedContext,
                  description));
      System.err.println("Added repository " + id);
      return 0;
    }
  }

  @Command(name = "list", description = "List repositories")
  static class RepoList implements Callable<Integer> {
    public Integer call() throws Exception {
      for (RepositoryDefinition r : new RepositoryService().list(root()))
        System.out.printf(
            "%s\t%s\t%s\t%s\t%s%n", r.id(), r.name(), r.type(), r.language(), r.path());
      return 0;
    }
  }

  @Command(name = "import", description = "Import YAML into SQLite")
  static class ImportCmd implements Callable<Integer> {
    @Option(names = "--root", description = "ArchContext workspace root")
    Path workspaceRoot;

    public Integer call() {
      new ImportService().importWorkspace(resolveRoot(workspaceRoot));
      System.err.println("Imported ArchContext YAML into .archcontext/archcontext.db");
      return 0;
    }
  }

  @Command(name = "export", description = "Export SQLite data to YAML")
  static class ExportCmd implements Callable<Integer> {
    @Option(names = "--root", description = "ArchContext workspace root")
    Path workspaceRoot;

    public Integer call() {
      new ExportService().exportWorkspace(resolveRoot(workspaceRoot));
      return 0;
    }
  }

  @Command(name = "model-export", description = "Export the architecture graph to a new file")
  static class ModelExport implements Callable<Integer> {
    @Option(names = "--root") Path root;
    @Option(names = "--output") Path output;
    @Option(names = "--ameff", description = "Use AMEFF 3.1 instead of YAML")
    boolean xml;
    @Option(names = "--schema-dir", description = "Validate XML using local AMEFF 3.1 schemas")
    Path schemaDir;
    @Option(names = "--compatibility", defaultValue = "strict", description = "strict or auto")
    String compatibility;
    @Option(names = "--compatibility-report", description = "Print JSON diagnostics without exporting")
    boolean report;
    @Option(names = "--mappings", description = "AMEFF-3.1 YAML mappings by element ID")
    Path mappings;
    public Integer call() throws Exception {
      try {
        if (report == (output != null)) throw new IllegalArgumentException("Specify either --output or --compatibility-report");
        if (!Set.of("strict", "auto").contains(compatibility)) throw new IllegalArgumentException("Expected strict or auto");
        var adapter = new ArchitectureExchange();
        if (report || compatibility.equals("auto")) {
          if (!xml) throw new IllegalArgumentException("Use --ameff for compatibility options");
          var result = adapter.translate(resolveRoot(root), mappings == null ? null : Files.readString(mappings), schemaDir);
          if (report || !result.report().ready()) {
            System.out.println(dev.archcontext.util.Json.write(result.report()));
            return result.report().ready() ? 0 : 2;
          }
          result.report().warnings().forEach(System.err::println);
          Files.writeString(output, result.xml(), StandardOpenOption.CREATE_NEW);
        } else {
          if (mappings != null) throw new IllegalArgumentException("Use --compatibility auto with --mappings");
          adapter.exportModel(resolveRoot(root), output, xml, schemaDir);
        }
      } catch (Exception ex) {
        System.err.println("model-export failed (" + ex.getClass().getSimpleName() + ") " + ex.getMessage());
        return 1;
      }
      return 0;
    }
  }

  @Command(name = "model-import", description = "Convert shared AMEFF 3.1 XML to a new YAML manifest for review")
  static class ModelImport implements Callable<Integer> {
    @Option(names = "--input", required = true) Path input;
    @Option(names = "--output", required = true) Path output;
    @Option(names = "--schema-dir", description = "Validate XML using local AMEFF 3.1 schemas")
    Path schemaDir;
    public Integer call() throws Exception {
      new ArchitectureExchange().importModel(input, output, schemaDir);
      return 0;
    }
  }

  @Command(name = "compliance", description = "Check an architecture workspace and report remaining conformance gaps")
  static class Compliance implements Callable<Integer> {
    @Option(names = "--root") Path root;
    @Option(names = "--standard", defaultValue = "archimate") String standard;
    @Option(names = "--version", defaultValue = "4") String version;
    @Option(names = "--report") Path report;
    @Option(names = "--require-conformance") boolean requireConformance;
    public Integer call() throws Exception {
      if (!"archimate".equalsIgnoreCase(standard) || !"4".equals(version))
        throw new IllegalArgumentException("Only ArchiMate 4 is supported");
      var result=new ComplianceReport().inspect(resolveRoot(root));
      String json=dev.archcontext.util.Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(result);
      if (report==null) System.out.println(json);
      else Files.writeString(report,json+"\n",StandardOpenOption.CREATE_NEW);
      if (!result.workspaceValid()) return 1;
      return requireConformance && !result.conformanceVerified() ? 2 : 0;
    }
  }

  @Command(name = "doctor", description = "Validate workspace")
  static class Doctor implements Callable<Integer> {
    @Option(names = "--root", description = "ArchContext workspace root")
    Path workspaceRoot;

    public Integer call() throws Exception {
      Path r = resolveRoot(workspaceRoot), dir = r.resolve(".archcontext");
      int issues = 0;
      if (!Files.isDirectory(dir)) {
        System.err.println("FAIL: .archcontext does not exist");
        return 1;
      }
      for (String f : List.of("solution.yaml", "repositories.yaml")) {
        if (Files.exists(dir.resolve(f))) System.err.println("OK: " + f);
        else {
          System.err.println("FAIL: missing " + f);
          issues++;
        }
      }
      try {
        new Database(dir.resolve("archcontext.db")).migrate();
        System.err.println("OK: SQLite DB can be opened");
      } catch (Exception e) {
        System.err.println("FAIL: SQLite DB: " + e.getMessage());
        issues++;
      }
      RepositoryService rs = new RepositoryService();
      var overrides = rs.localOverrides(r);
      for (RepositoryDefinition repo : rs.list(r)) {
        Path p = rs.resolvePath(r, repo, overrides);
        if (p != null && Files.exists(p))
          System.err.println("OK: repository " + repo.id() + " path exists: " + p);
        else {
          System.err.println("WARN: repository " + repo.id() + " path missing: " + p);
        }
      }
      return issues == 0 ? 0 : 1;
    }
  }

  @Command(name = "mcp", description = "Start MCP stdio server")
  static class Mcp implements Callable<Integer> {
    @Option(names = "--root", description = "ArchContext workspace root")
    Path workspaceRoot;

    public Integer call() throws Exception {
      System.setProperty("org.slf4j.simpleLogger.logFile", "System.err");
      Path r = resolveRoot(workspaceRoot);
      new WorkspaceService().requireImportedWorkspace(r);
      new ArchContextMcpServer(r).run();
      return 0;
    }
  }
}
