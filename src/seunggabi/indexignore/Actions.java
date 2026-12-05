package seunggabi.indexignore;

import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.DumbAwareAction;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Tools → Index Ignore actions. */
final class Actions {
  private Actions() {}

  /** Applies the file now (it also applies by itself on every edit). */
  public static final class Apply extends DumbAwareAction {
    @Override public void actionPerformed(AnActionEvent e) {
      Project p = e.getProject();
      if (p == null) return;
      IndexIgnore ii = IndexIgnore.get(p);
      Path f = ii.file();
      if (f == null || !Files.isRegularFile(f)) {
        new Create().actionPerformed(e);
        return;
      }
      String text = ii.readText(f);
      ii.applyText(text == null ? "" : text);
    }

    @Override public void update(AnActionEvent e) {
      e.getPresentation().setEnabled(e.getProject() != null);
    }

    @Override public ActionUpdateThread getActionUpdateThread() {
      return ActionUpdateThread.BGT;
    }
  }

  /** Opens the file, or offers the default one when there is none. */
  public static final class Create extends DumbAwareAction {
    @Override public void actionPerformed(AnActionEvent e) {
      Project p = e.getProject();
      if (p == null) return;
      IndexIgnore ii = IndexIgnore.get(p);
      Path f = ii.file();
      if (f == null) return;
      if (Files.isRegularFile(f)) {
        VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(f);
        if (vf != null) new OpenFileDescriptor(p, vf).navigate(true);
        return;
      }
      ApplicationManager.getApplication().executeOnPooledThread(() -> {
        List<IndexIgnore.Candidate> candidates = ii.candidates();
        ApplicationManager.getApplication().invokeLater(() -> {
          if (candidates.isEmpty()) {
            ii.writeFile(IndexIgnore.defaultText(List.of()));
            VirtualFile vf = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(f);
            if (vf != null) new OpenFileDescriptor(p, vf).navigate(true);
          } else {
            ii.createDefault(candidates);
          }
        }, p.getDisposed());
      });
    }

    @Override public void update(AnActionEvent e) {
      e.getPresentation().setEnabled(e.getProject() != null);
    }

    @Override public ActionUpdateThread getActionUpdateThread() {
      return ActionUpdateThread.BGT;
    }
  }
}
