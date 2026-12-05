package seunggabi.indexignore;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.startup.ProjectActivity;
import kotlin.Unit;
import kotlin.coroutines.Continuation;

/** Starts listening for {@code .indexignore} changes and applies or offers it once the project is open. */
public final class Startup implements ProjectActivity {
  @Override public Object execute(Project project, Continuation<? super Unit> c) {
    IndexIgnore.get(project).start();
    return Unit.INSTANCE;
  }
}
