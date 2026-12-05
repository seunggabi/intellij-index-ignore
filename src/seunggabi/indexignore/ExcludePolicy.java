package seunggabi.indexignore;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.roots.impl.DirectoryIndexExcludePolicy;

/** Hands the folders matched by .indexignore / .analysisignore to IntelliJ as excluded, without touching .iml. */
public final class ExcludePolicy implements DirectoryIndexExcludePolicy {
  private final Project project;

  public ExcludePolicy(Project project) {
    this.project = project;
  }

  @Override public String[] getExcludeUrlsForProject() {
    if (project.isDisposed()) return new String[0];
    return IndexIgnore.get(project).excluded().toArray(new String[0]);
  }
}
