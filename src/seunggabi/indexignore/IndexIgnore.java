package seunggabi.indexignore;

import com.intellij.ide.util.PropertiesComponent;
import com.intellij.notification.Notification;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.command.WriteCommandAction;
import com.intellij.openapi.components.Service;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.editor.EditorFactory;
import com.intellij.openapi.editor.event.DocumentEvent;
import com.intellij.openapi.editor.event.DocumentListener;
import com.intellij.openapi.fileEditor.FileDocumentManager;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.module.Module;
import com.intellij.openapi.module.ModuleManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.project.ProjectUtil;
import com.intellij.openapi.roots.ContentEntry;
import com.intellij.openapi.roots.ExcludeFolder;
import com.intellij.openapi.roots.ModuleRootManager;
import com.intellij.openapi.roots.ModuleRootModificationUtil;
import com.intellij.openapi.util.Computable;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VfsUtilCore;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.openapi.vfs.VirtualFileManager;
import com.intellij.openapi.vfs.newvfs.BulkFileListener;
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent;
import com.intellij.openapi.vfs.newvfs.events.VFileEvent;
import com.intellij.util.Alarm;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * Per-project engine: reads {@code .indexignore} from the project folder, finds the folders it matches and turns them
 * into excluded folders of the module that contains them. Only folders this plugin excluded are ever un-excluded
 * (their URLs are kept in {@link PropertiesComponent}), so exclusions made by hand stay as they are.
 */
@Service(Service.Level.PROJECT)
public final class IndexIgnore implements Disposable {
  static final String FILE_NAME = ".indexignore";
  static final String GROUP = "Index Ignore";
  private static final String OURS = "indexignore.excluded";
  private static final String OFFERED = "indexignore.offered";
  private static final Logger LOG = Logger.getInstance(IndexIgnore.class);
  private static final int MAX_DEPTH = 16;
  private static final int MAX_DIRS = 200_000;

  /** Never offered by default: build tools and SDKs rely on these being indexed (or handle them already). */
  static final Set<String> NEVER = Set.of("node_modules", "build", "out", "target", ".venv", "venv", ".git", ".idea",
      ".gradle", ".mvn", "src");
  /** Offered in the default file when such a folder exists. */
  static final List<String> SAFE = List.of(".omc", ".claude", "dist", "coverage", ".next", ".nuxt", ".turbo", ".cache",
      ".parcel-cache", ".pytest_cache", ".mypy_cache", ".ruff_cache", "__pycache__", "logs", "tmp");

  /** One folder to exclude or un-exclude. */
  record Change(String url, String path, boolean exclude, String source) {}

  /** One line proposed for a new {@code .indexignore}, with the folders it would match. */
  record Candidate(String entry, List<String> matches, String source, boolean safe) {}

  private final Project project;
  private final Alarm alarm;
  private volatile String lastHandledText;
  private volatile IgnoreRules rules;
  private Notification pending;

  public IndexIgnore(Project project) {
    this.project = project;
    this.alarm = new Alarm(Alarm.ThreadToUse.POOLED_THREAD, this);
  }

  static IndexIgnore get(Project p) {
    return p.getService(IndexIgnore.class);
  }

  @Override public void dispose() {}

  // ---- files -------------------------------------------------------------------------------------------------------

  Path base() {
    VirtualFile dir = ProjectUtil.guessProjectDir(project);
    return dir == null ? null : dir.toNioPath();
  }

  Path file() {
    Path b = base();
    return b == null ? null : b.resolve(FILE_NAME);
  }

  String readText(Path p) {
    try {
      return p != null && Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : null;
    } catch (IOException e) {
      LOG.warn(e);
      return null;
    }
  }

  IgnoreRules rules() {
    IgnoreRules r = rules;
    if (r == null) {
      String text = readText(file());
      r = rules = IgnoreRules.parse(text == null ? "" : text);
    }
    return r;
  }

  // ---- startup and listening ---------------------------------------------------------------------------------------

  /**
   * When it applies, so nothing waits for a click: when the project opens, 1 s after the last edit of .indexignore in
   * the editor (saved or not), when the file changes on disk (git checkout, another editor), and when a matching
   * folder is created.
   */
  void start() {
    project.getMessageBus().connect(this).subscribe(VirtualFileManager.VFS_CHANGES, new BulkFileListener() {
      @Override public void after(List<? extends VFileEvent> events) {
        onVfs(events);
      }
    });
    EditorFactory.getInstance().getEventMulticaster().addDocumentListener(new DocumentListener() {
      @Override public void documentChanged(DocumentEvent e) {
        VirtualFile vf = FileDocumentManager.getInstance().getFile(e.getDocument());
        Path f = file();
        if (vf == null || f == null || !vf.isInLocalFileSystem() || !vf.toNioPath().equals(f)) return;
        String text = e.getDocument().getText();
        schedule(() -> handle(text));
      }
    }, this);
    Path f = file();
    if (f == null) return;
    if (Files.isRegularFile(f)) {
      handle(readText(f));
    } else if (!PropertiesComponent.getInstance(project).getBoolean(OFFERED)) {
      List<Candidate> candidates = candidates();
      if (!candidates.isEmpty() && candidates.stream().anyMatch(Candidate::safe)) {
        ApplicationManager.getApplication().invokeLater(() -> offerDefault(candidates), project.getDisposed());
      }
    }
  }

  private void schedule(Runnable r) {
    alarm.cancelAllRequests();
    alarm.addRequest(r, 1000);
  }

  private void onVfs(List<? extends VFileEvent> events) {
    Path f = file();
    if (f == null) return;
    String filePath = f.toString().replace('\\', '/');
    String basePath = f.getParent().toString().replace('\\', '/');
    boolean fileChanged = false;
    List<String> newDirs = new ArrayList<>();
    for (VFileEvent e : events) {
      String p = e.getPath();
      if (p.equals(filePath)) fileChanged = true;
      else if (e instanceof VFileCreateEvent c && c.isDirectory() && p.startsWith(basePath + "/")) newDirs.add(p);
    }
    if (fileChanged) schedule(() -> handle(readText(file())));
    if (!newDirs.isEmpty() && Files.isRegularFile(f)) {
      ApplicationManager.getApplication().executeOnPooledThread(() -> newFolders(basePath, newDirs));
    }
  }

  /** Applies this text of .indexignore (null = no file: everything the plugin excluded is indexed again). */
  private void handle(String text) {
    if (project.isDisposed() || Objects.equals(text, lastHandledText)) return;
    lastHandledText = text;
    IgnoreRules r = IgnoreRules.parse(text == null ? "" : text);
    rules = r;
    List<Change> changes = changes(r);
    if (!changes.isEmpty()) ApplicationManager.getApplication().invokeLater(() -> apply(changes, true), project.getDisposed());
  }

  /** A folder created later (say, dist/ after a build) is excluded right away when the applied rules match it. */
  private void newFolders(String basePath, List<String> dirs) {
    IgnoreRules r = rules();
    if (r.isEmpty()) return;
    Set<String> excluded = excludedUrls();
    List<Change> add = new ArrayList<>();
    for (String d : dirs) {
      String rel = d.substring(basePath.length() + 1);
      if (!r.isIgnored(rel, true) || ancestorIgnored(r, rel)) continue;
      String url = VfsUtilCore.pathToUrl(d);
      if (!excluded.contains(url)) add.add(new Change(url, rel, true, FILE_NAME));
    }
    if (!add.isEmpty()) ApplicationManager.getApplication().invokeLater(() -> apply(add, true), project.getDisposed());
  }

  private static boolean ancestorIgnored(IgnoreRules r, String rel) {
    for (int i = rel.indexOf('/'); i > 0; i = rel.indexOf('/', i + 1)) {
      if (r.isIgnored(rel.substring(0, i), true)) return true;
    }
    return false;
  }

  // ---- diff --------------------------------------------------------------------------------------------------------

  Set<String> ours() {
    List<String> l = PropertiesComponent.getInstance(project).getList(OURS);
    return l == null ? new LinkedHashSet<>() : new LinkedHashSet<>(l);
  }

  Set<String> excludedUrls() {
    return ApplicationManager.getApplication().runReadAction((Computable<Set<String>>) () -> {
      Set<String> out = new HashSet<>();
      if (project.isDisposed()) return out;
      for (Module m : ModuleManager.getInstance(project).getModules()) {
        for (ContentEntry ce : ModuleRootManager.getInstance(m).getContentEntries()) out.addAll(ce.getExcludeFolderUrls());
      }
      return out;
    });
  }

  private List<String> contentRootUrls() {
    return ApplicationManager.getApplication().runReadAction((Computable<List<String>>) () -> {
      List<String> out = new ArrayList<>();
      if (project.isDisposed()) return out;
      for (Module m : ModuleManager.getInstance(project).getModules()) {
        for (ContentEntry ce : ModuleRootManager.getInstance(m).getContentEntries()) out.add(ce.getUrl());
      }
      return out;
    });
  }

  /** What applying these rules would do: folders to exclude, and folders this plugin excluded that no longer match. */
  List<Change> changes(IgnoreRules r) {
    Path base = base();
    if (base == null) return List.of();
    Set<String> excluded = excludedUrls();
    Set<String> ours = ours();
    ours.retainAll(excluded);
    Set<String> manual = new HashSet<>(excluded);
    manual.removeAll(ours);
    List<String> roots = contentRootUrls();
    boolean walkNodeModules = r.rules().stream().anyMatch(x -> x.pattern().contains("node_modules"));
    Map<String, String> want = new TreeMap<>();
    if (!r.isEmpty()) {
      walk(base, (rel, url) -> {
        if (manual.contains(url)) return false;
        if (r.isIgnored(rel, true)) {
          if (inContent(url, roots)) want.put(url, rel);
          return false;
        }
        return walkNodeModules || !rel.endsWith("node_modules") || rel.contains("node_modules/");
      });
    }
    List<Change> out = new ArrayList<>();
    for (Map.Entry<String, String> e : want.entrySet()) {
      if (!ours.contains(e.getKey())) out.add(new Change(e.getKey(), e.getValue(), true, FILE_NAME));
    }
    String baseUrl = VfsUtilCore.pathToUrl(base.toString());
    for (String url : ours) {
      if (!want.containsKey(url)) {
        String rel = url.startsWith(baseUrl + "/") ? url.substring(baseUrl.length() + 1) : url;
        // still matched (the folder is only gone for now, say dist/ after a clean): keep the exclusion
        if (r.isIgnored(rel, true) || ancestorIgnored(r, rel)) continue;
        out.add(new Change(url, rel, false, "removed from " + FILE_NAME));
      }
    }
    return out;
  }

  private static boolean inContent(String url, List<String> roots) {
    for (String root : roots) {
      if (url.startsWith(root + "/")) return true;
    }
    return false;
  }

  /** Visits folders below base (not base itself); the visitor returns whether to go into the folder. */
  private interface DirVisitor {
    boolean visit(String rel, String url);
  }

  private static void walk(Path base, DirVisitor visitor) {
    FileTypeManager ftm = FileTypeManager.getInstance();
    int[] count = {0};
    try {
      Files.walkFileTree(base, Set.of(), MAX_DEPTH, new SimpleFileVisitor<>() {
        @Override public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
          if (dir.equals(base)) return FileVisitResult.CONTINUE;
          if (++count[0] > MAX_DIRS) return FileVisitResult.TERMINATE;
          String name = dir.getFileName().toString();
          if (name.equals(".git") || name.equals(".idea") || ftm.isFileIgnored(name)
              || Files.isSymbolicLink(dir)) return FileVisitResult.SKIP_SUBTREE;
          String rel = base.relativize(dir).toString().replace('\\', '/');
          String url = VfsUtilCore.pathToUrl(dir.toString().replace('\\', '/'));
          return visitor.visit(rel, url) ? FileVisitResult.CONTINUE : FileVisitResult.SKIP_SUBTREE;
        }

        @Override public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
          return FileVisitResult.CONTINUE;
        }

        @Override public FileVisitResult visitFileFailed(Path file, IOException exc) {
          return FileVisitResult.CONTINUE;
        }
      });
    } catch (IOException e) {
      LOG.warn(e);
    }
  }

  // ---- default file ------------------------------------------------------------------------------------------------

  /** Safe folder names that exist here, plus {@code .gitignore} lines that match folders (never the NEVER ones). */
  List<Candidate> candidates() {
    Path base = base();
    if (base == null) return List.of();
    Map<String, List<String>> byName = new LinkedHashMap<>();
    List<String[]> allDirs = new ArrayList<>(); // rel, url
    walk(base, (rel, url) -> {
      String name = rel.substring(rel.lastIndexOf('/') + 1);
      if (NEVER.contains(name)) return false;
      allDirs.add(new String[]{rel, url});
      if (SAFE.contains(name)) {
        byName.computeIfAbsent(name, k -> new ArrayList<>()).add(rel);
        return false;
      }
      return rel.chars().filter(ch -> ch == '/').count() < 5;
    });
    Map<String, Candidate> out = new LinkedHashMap<>();
    for (String name : SAFE) {
      List<String> found = byName.get(name);
      if (found == null) continue;
      // a name found only at the top is written root-relative, so a same-named folder deeper down stays indexed
      String entry = found.size() == 1 && found.get(0).equals(name) ? "/" + name + "/" : name + "/";
      out.put(entry, new Candidate(entry, found, "default", true));
    }
    // folders excluded by hand now: writing them down makes them part of the shared file (they stay hand-made)
    String baseUrl = VfsUtilCore.pathToUrl(base.toString().replace('\\', '/'));
    for (String url : new java.util.TreeSet<>(excludedUrls())) {
      if (!url.startsWith(baseUrl + "/") || ours().contains(url)) continue;
      String rel = url.substring(baseUrl.length() + 1);
      String entry = "/" + rel + "/";
      if (!out.containsKey(entry) && Files.isDirectory(base.resolve(rel))) {
        out.put(entry, new Candidate(entry, List.of(rel), "excluded now", true));
      }
    }
    String gitignore = readText(base.resolve(".gitignore"));
    if (gitignore != null) {
      for (IgnoreRules.Rule rule : IgnoreRules.parse(gitignore).rules()) {
        if (rule.negated()) continue;
        String last = rule.pattern().substring(rule.pattern().lastIndexOf('/') + 1);
        if (NEVER.contains(last)) continue;
        IgnoreRules one = IgnoreRules.parse(rule.line());
        List<String> matches = new ArrayList<>();
        for (String[] d : allDirs) {
          if (one.isIgnored(d[0], true) && !ancestorIgnored(one, d[0])) matches.add(d[0]);
        }
        if (matches.isEmpty() || matches.stream().anyMatch(m -> NEVER.contains(m.substring(m.lastIndexOf('/') + 1)))) continue;
        String entry = rule.line().trim();
        Candidate same = out.values().stream()
            .filter(c -> c.safe() && c.matches().equals(matches)).findFirst().orElse(null);
        if (same != null) {
          out.put(same.entry(), new Candidate(same.entry(), same.matches(), ".gitignore", true));
        } else if (!out.containsKey(entry)) {
          out.put(entry, new Candidate(entry, matches, ".gitignore", false));
        }
      }
    }
    return new ArrayList<>(out.values());
  }

  static String defaultText(Collection<String> entries) {
    StringBuilder b = new StringBuilder()
        .append("# Folders IntelliJ should not index, in .gitignore syntax (plugin: Index Ignore).\n")
        .append("# Matching folders become excluded folders; changes apply 1 second after you stop typing.\n")
        .append("# Keep node_modules, build/out/target and .venv indexed: build tools and SDKs need them.\n\n");
    for (String e : entries) b.append(e).append('\n');
    return b.toString();
  }

  // ---- UI flows ----------------------------------------------------------------------------------------------------

  private void expirePending() {
    if (pending != null) pending.expire();
    pending = null;
  }

  void offerDefault(List<Candidate> candidates) {
    PropertiesComponent.getInstance(project).setValue(OFFERED, true);
    long safe = candidates.stream().filter(Candidate::safe).count();
    Notification n = new Notification(GROUP, "Exclude tool folders from indexing?",
        "No " + FILE_NAME + " here yet. " + safe + " folder" + (safe == 1 ? "" : "s")
            + " (" + String.join(", ", candidates.stream().filter(Candidate::safe).map(Candidate::entry).limit(4).toList())
            + (safe > 4 ? ", …" : "") + ") could be left out of the index.",
        NotificationType.INFORMATION);
    n.addAction(NotificationAction.createSimpleExpiring("Review…", () -> createDefault(candidates)));
    n.addAction(NotificationAction.createSimpleExpiring("Not now", () -> {}));
    expirePending();
    pending = n;
    n.notify(project);
  }

  /** Shows the candidates, writes the chosen ones to a new {@code .indexignore} and applies it. */
  void createDefault(List<Candidate> candidates) {
    List<PreviewDialog.Row> rows = new ArrayList<>();
    for (Candidate c : candidates) {
      String m = c.matches().size() == 1 ? c.matches().get(0)
          : c.matches().size() + " folders: " + String.join(", ", c.matches().stream().limit(3).toList())
              + (c.matches().size() > 3 ? ", …" : "");
      rows.add(new PreviewDialog.Row(c.safe(), c.entry(), m, c.source()));
    }
    PreviewDialog d = new PreviewDialog(project, "Create " + FILE_NAME,
        "Checked lines go into " + FILE_NAME + " in the project folder; the folders they match are excluded from indexing.",
        new String[]{"Line", "Matches", "Source"}, rows, "Create and Apply");
    if (!d.showAndGet()) return;
    List<String> entries = d.checked().stream().map(PreviewDialog.Row::first).toList();
    String text = defaultText(entries);
    writeFile(text);
    applyText(text);
  }

  void writeFile(String text) {
    Path f = file();
    if (f == null) return;
    lastHandledText = text;
    rules = null;
    VirtualFile dir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(f.getParent());
    if (dir == null) return;
    WriteCommandAction.runWriteCommandAction(project, "Create " + FILE_NAME, null, () -> {
      try {
        VirtualFile vf = dir.findChild(FILE_NAME);
        if (vf == null) vf = dir.createChildData(this, FILE_NAME);
        VfsUtil.saveText(vf, text);
      } catch (IOException e) {
        LOG.warn(e);
      }
    });
  }

  /** Computes the changes for this text in the background and applies all of them. */
  void applyText(String text) {
    ApplicationManager.getApplication().executeOnPooledThread(() -> {
      List<Change> changes = changes(IgnoreRules.parse(text));
      ApplicationManager.getApplication().invokeLater(() -> {
        if (changes.isEmpty()) {
          info("Nothing to change", FILE_NAME + " matches the excluded folders already.");
        } else {
          apply(changes, false);
        }
      }, project.getDisposed());
    });
  }

  /** Changes module roots on the EDT; remembers which exclusions are ours. */
  void apply(List<Change> changes, boolean quiet) {
    if (project.isDisposed() || changes.isEmpty()) return;
    Map<String, Boolean> todo = new LinkedHashMap<>();
    for (Change c : changes) todo.put(c.url(), c.exclude());
    Set<String> ours = ours();
    int excluded = 0, restored = 0;
    for (Module m : ModuleManager.getInstance(project).getModules()) {
      List<String> add = new ArrayList<>(), remove = new ArrayList<>();
      for (ContentEntry ce : ModuleRootManager.getInstance(m).getContentEntries()) {
        Set<String> present = new HashSet<>(ce.getExcludeFolderUrls());
        for (Map.Entry<String, Boolean> t : todo.entrySet()) {
          String url = t.getKey();
          if (t.getValue()) {
            if (url.startsWith(ce.getUrl() + "/") && !present.contains(url) && innermost(ce.getUrl(), url)) add.add(url);
          } else if (present.contains(url)) {
            remove.add(url);
          }
        }
      }
      if (add.isEmpty() && remove.isEmpty()) continue;
      ModuleRootModificationUtil.updateModel(m, model -> {
        for (ContentEntry ce : model.getContentEntries()) {
          for (String url : add) {
            if (url.startsWith(ce.getUrl() + "/") && innermost(ce.getUrl(), url)) ce.addExcludeFolder(url);
          }
          for (ExcludeFolder ef : ce.getExcludeFolders()) {
            if (remove.contains(ef.getUrl())) ce.removeExcludeFolder(ef);
          }
        }
      });
      excluded += add.size();
      restored += remove.size();
      ours.addAll(add);
      ours.removeAll(remove);
    }
    for (Map.Entry<String, Boolean> t : todo.entrySet()) {
      if (!t.getValue()) ours.remove(t.getKey());
    }
    PropertiesComponent props = PropertiesComponent.getInstance(project);
    props.setList(OURS, new ArrayList<>(ours));
    List<String> parts = new ArrayList<>();
    if (excluded > 0) parts.add("Excluded " + excluded + " folder" + (excluded == 1 ? "" : "s"));
    if (restored > 0) parts.add((parts.isEmpty() ? "I" : "i") + "ndexing " + restored + " again");
    if (!parts.isEmpty()) info(FILE_NAME + " applied", String.join(", ", parts) + ".");
    else if (!quiet) info(FILE_NAME + " applied", "Nothing to change.");
  }

  /** True when no other content root of the project sits between root and url (nested modules own their folders). */
  private boolean innermost(String rootUrl, String url) {
    for (String other : contentRootUrlsOnEdt()) {
      if (other.length() > rootUrl.length() && other.startsWith(rootUrl + "/") && url.startsWith(other + "/")) return false;
    }
    return true;
  }

  private List<String> contentRootUrlsOnEdt() {
    List<String> out = new ArrayList<>();
    for (Module m : ModuleManager.getInstance(project).getModules()) {
      for (ContentEntry ce : ModuleRootManager.getInstance(m).getContentEntries()) out.add(ce.getUrl());
    }
    return out;
  }

  private void info(String title, String content) {
    new Notification(GROUP, title, content, NotificationType.INFORMATION).notify(project);
  }
}
