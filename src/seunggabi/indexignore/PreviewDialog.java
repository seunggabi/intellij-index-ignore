package seunggabi.indexignore;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.DialogWrapper;
import com.intellij.ui.components.JBLabel;
import com.intellij.ui.components.JBScrollPane;
import com.intellij.ui.table.JBTable;
import com.intellij.util.ui.JBUI;

import javax.swing.JComponent;
import javax.swing.JPanel;
import javax.swing.table.AbstractTableModel;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.ArrayList;
import java.util.List;

/** A checkbox table: one row per folder (or line) with what happens to it and where it came from. */
final class PreviewDialog extends DialogWrapper {
  record Row(boolean checked, String first, String second, String source) {}

  private final String description;
  private final String[] columns;
  private final List<Row> rows;
  private final boolean[] checked;

  PreviewDialog(Project project, String title, String description, String[] columns, List<Row> rows, String okText) {
    super(project);
    this.description = description;
    this.columns = columns;
    this.rows = rows;
    this.checked = new boolean[rows.size()];
    for (int i = 0; i < rows.size(); i++) checked[i] = rows.get(i).checked();
    setTitle(title);
    setOKButtonText(okText);
    init();
  }

  List<Row> checked() {
    List<Row> out = new ArrayList<>();
    for (int i = 0; i < rows.size(); i++) if (checked[i]) out.add(rows.get(i));
    return out;
  }

  @Override protected JComponent createCenterPanel() {
    AbstractTableModel model = new AbstractTableModel() {
      @Override public int getRowCount() {
        return rows.size();
      }

      @Override public int getColumnCount() {
        return columns.length + 1;
      }

      @Override public String getColumnName(int c) {
        return c == 0 ? "" : columns[c - 1];
      }

      @Override public Class<?> getColumnClass(int c) {
        return c == 0 ? Boolean.class : String.class;
      }

      @Override public boolean isCellEditable(int r, int c) {
        return c == 0;
      }

      @Override public Object getValueAt(int r, int c) {
        Row row = rows.get(r);
        return switch (c) {
          case 0 -> checked[r];
          case 1 -> row.first();
          case 2 -> row.second();
          default -> row.source();
        };
      }

      @Override public void setValueAt(Object v, int r, int c) {
        if (c == 0) {
          checked[r] = Boolean.TRUE.equals(v);
          fireTableCellUpdated(r, c);
        }
      }
    };
    JBTable table = new JBTable(model);
    table.getColumnModel().getColumn(0).setMaxWidth(JBUI.scale(32));
    table.getColumnModel().getColumn(1).setPreferredWidth(JBUI.scale(220));
    table.getColumnModel().getColumn(2).setPreferredWidth(JBUI.scale(260));
    table.getColumnModel().getColumn(3).setPreferredWidth(JBUI.scale(130));
    table.setStriped(true);
    JPanel panel = new JPanel(new BorderLayout(0, JBUI.scale(8)));
    panel.add(new JBLabel(description), BorderLayout.NORTH);
    JBScrollPane scroll = new JBScrollPane(table);
    scroll.setPreferredSize(new Dimension(JBUI.scale(640), JBUI.scale(Math.min(420, 60 + rows.size() * 24))));
    panel.add(scroll, BorderLayout.CENTER);
    return panel;
  }
}
