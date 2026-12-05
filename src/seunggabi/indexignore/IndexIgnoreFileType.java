package seunggabi.indexignore;

import com.intellij.icons.AllIcons;
import com.intellij.openapi.fileTypes.LanguageFileType;
import com.intellij.openapi.fileTypes.PlainTextLanguage;

import javax.swing.Icon;

/** Own file type for .indexignore, plain-text based, so the editor shows no "re-assigned to plain text" banner. */
public final class IndexIgnoreFileType extends LanguageFileType {
  public static final IndexIgnoreFileType INSTANCE = new IndexIgnoreFileType();

  private IndexIgnoreFileType() {
    super(PlainTextLanguage.INSTANCE, true);
  }

  @Override public String getName() {
    return "IndexIgnore";
  }

  @Override public String getDescription() {
    return ".indexignore (folders excluded from indexing)";
  }

  @Override public String getDefaultExtension() {
    return "";
  }

  @Override public Icon getIcon() {
    return AllIcons.FileTypes.Text;
  }
}
