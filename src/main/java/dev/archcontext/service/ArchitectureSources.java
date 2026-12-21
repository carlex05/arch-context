package dev.archcontext.service;

import static dev.archcontext.service.WorkspaceFormatService.*;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Resolve declared fragments only. No traversal into backups, source repositories or symlinks. */
final class ArchitectureSources {
  private ArchitectureSources() {}

  static Manifest resolve(Path dir, Manifest manifest) throws IOException {
    return resolve(dir,manifest,null);
  }

  static Manifest resolve(Path dir,Manifest manifest,Map<String,String> origins) throws IOException {
    Architecture a = manifest.architecture();
    index(a,WorkspaceFormatService.MANIFEST,origins);
    if (a.sources().isEmpty()) return manifest;
    Set<Path> files = new TreeSet<>();
    Path base = dir.toAbsolutePath().normalize();
    if (Files.isSymbolicLink(base)) throw new IOException("Symbolic workspace directory");
    for (String source : a.sources()) {
      if (source == null || !source.startsWith("architecture/") || source.contains("\\")
          || source.contains(":") || source.contains(".."))
        throw new IOException("Invalid architecture source: " + source);
      boolean recursive = source.endsWith("/**/*.yaml");
      String prefix = recursive ? source.substring(0,source.length()-10) : source;
      Path path = base.resolve(prefix).normalize();
      if (!path.startsWith(base.resolve("architecture"))) throw new IOException("Outside architecture/");
      for (Path cur=path; !cur.equals(base); cur=cur.getParent())
        if (Files.isSymbolicLink(cur)) throw new IOException("Symbolic source: " + cur);
      if (recursive) {
        if (!Files.isDirectory(path)) throw new IOException("Missing source folder: "+path);
        try (var walk=Files.walk(path)) {
          for (Path entry : walk.toList()) {
            if (Files.isSymbolicLink(entry)) throw new IOException("Symbolic source: "+entry);
            if (Files.isDirectory(entry) || !entry.toString().endsWith(".yaml")) continue;
            include(files,entry);
          }
        }
      } else include(files,path);
    }
    List<Element> nodes = new ArrayList<>(a.elements());
    List<Relationship> edges = new ArrayList<>(a.relationships());
    List<Viewpoint> points = new ArrayList<>(a.viewpoints());
    List<View> views = new ArrayList<>(a.views());
    List<Profile> profiles = new ArrayList<>(a.profiles());
    List<Impact> impacts = new ArrayList<>(a.impacts());
    for (Path file : files) {
      try {
        Architecture part=YAML.readValue(file.toFile(),Architecture.class);
        if (part==null || !part.sources().isEmpty()) throw new IOException("Invalid or nested source");
        index(part,base.relativize(file).toString().replace('\\','/'),origins);
        if (part.elements()!=null) nodes.addAll(part.elements());
        if (part.relationships()!=null) edges.addAll(part.relationships());
        points.addAll(part.viewpoints());
        views.addAll(part.views());
        profiles.addAll(part.profiles());
        impacts.addAll(part.impacts());
      } catch (IOException e) {
        throw new IOException("Cannot load "+base.relativize(file)+": "+e.getMessage(),e);
      }
    }
    return new Manifest(manifest.formatVersion(),manifest.metamodel(),manifest.metamodelVersion(),
        new Architecture(nodes,edges,points,views,List.of(),profiles,impacts));
  }

  private static void index(Architecture part,String file,Map<String,String> origins) {
    if (origins==null) return;
    if (part.elements()!=null) for (var e : part.elements()) if (e!=null) origins.put(e.id(),file);
    if (part.relationships()!=null) for (var r : part.relationships()) if (r!=null) origins.put(r.id(),file);
    for (var v : part.views()) if (v!=null) origins.put(v.id(),file);
    for (var p : part.viewpoints()) if (p!=null) origins.put(p.id(),file);
  }

  private static void include(Set<Path> files, Path path) throws IOException {
    if (!isYaml(path) || !Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || !files.add(path))
      throw new IOException("Missing, duplicate or invalid source: "+path);
  }
}
