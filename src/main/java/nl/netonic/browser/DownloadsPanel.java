package nl.netonic.browser;

import com.intellij.icons.AllIcons;
import com.intellij.ide.actions.RevealFileAction;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.fileTypes.FileTypeManager;
import com.intellij.openapi.ui.popup.JBPopup;
import com.intellij.openapi.ui.popup.JBPopupFactory;
import com.intellij.openapi.util.Disposer;
import com.intellij.ui.JBColor;
import com.intellij.ui.components.ActionLink;
import com.intellij.ui.components.JBLabel;
import com.intellij.util.ui.JBUI;
import com.intellij.util.ui.UIUtil;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.FlowLayout;
import java.awt.event.ActionListener;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JPanel;
import javax.swing.JProgressBar;
import nl.netonic.browser.DownloadList.Item;
import nl.netonic.browser.core.DownloadEvents;
import nl.netonic.browser.core.DownloadEvents.Phase;
import org.jetbrains.annotations.Nullable;

/**
 * The popover of a browser tab's Downloads button, as a browser's download bubble: this session's downloads
 * ({@link DownloadList}), newest first, each with its progress and Cancel, or Open / Reveal once saved. It opens
 * by itself when a download starts in the tab, without taking the keyboard from the page.
 */
final class DownloadsPanel extends JPanel {
  private static final int PANEL_WIDTH = 340;

  private final JPanel rows = new JPanel();
  private final JPanel footer = new JPanel(new FlowLayout(FlowLayout.LEFT, 0, 0));
  private final ActionLink clear = new ActionLink("Clear List", (ActionListener) e -> DownloadList.clearFinished());
  private final List<Row> shown = new ArrayList<>();
  private final Project project;
  private @Nullable JBPopup popup;

  private DownloadsPanel(Project project) {
    super(new BorderLayout());
    this.project = project;
    setBorder(JBUI.Borders.empty(4, 10, 8, 10));
    rows.setLayout(new BoxLayout(rows, BoxLayout.Y_AXIS));
    add(rows, BorderLayout.CENTER);
    ActionLink folder = new ActionLink("Open Downloads Folder", (ActionListener) e -> RevealFileAction.openDirectory(folder()));
    footer.add(folder);
    footer.add(Box.createHorizontalStrut(JBUI.scale(16)));
    footer.add(clear);
    footer.setBorder(JBUI.Borders.emptyTop(8));
    add(footer, BorderLayout.SOUTH);
  }

  static JBPopup create(Project project, Disposable parent) {
    DownloadsPanel panel = new DownloadsPanel(project);
    JBPopup popup = JBPopupFactory.getInstance().createComponentPopupBuilder(panel, null)
        .setTitle("Downloads")
        // it opens by itself while the user may be typing in the page: don't take the keyboard
        .setRequestFocus(false)
        .setCancelOnClickOutside(true)
        .setCancelKeyEnabled(true)
        .setResizable(false)
        .setMovable(false)
        .createPopup();
    panel.popup = popup;
    Disposer.register(parent, popup);
    DownloadList.addListener(panel::refresh, popup);
    panel.refresh();
    return popup;
  }

  /** The list changed (a download started, progressed, finished, was cleared). EDT. */
  private void refresh() {
    List<Item> items = DownloadList.items();
    boolean same = items.size() == shown.size();
    for (int i = 0; same && i < items.size(); i++) same = items.get(i) == shown.get(i).item;
    if (same) {
      shown.forEach(Row::update);
    } else {
      rows.removeAll();
      shown.clear();
      for (Item item : items) {
        Row row = new Row(item, this::open);
        shown.add(row);
        rows.add(row);
      }
      if (items.isEmpty()) {
        JBLabel none = new JBLabel("No downloads in this session");
        none.setForeground(UIUtil.getContextHelpForeground());
        none.setBorder(JBUI.Borders.empty(8, 0));
        rows.add(none);
      }
    }
    clear.setVisible(items.stream().anyMatch(i -> i.phase != Phase.DOWNLOADING));
    revalidate();
    repaint();
    JBPopup p = popup;
    if (!same && p != null && p.isVisible()) p.pack(false, true);
    if (p != null && p.isVisible()) DownloadList.seen();
  }

  /** Open of a row: a PDF opens in a PhpStorm tab, which the popover would cover, so it closes then. */
  private void open(Path path) {
    if (Downloads.open(project, path) && popup != null && !popup.isDisposed()) popup.cancel();
  }

  /** Where the newest saved download went, else Chromium's default folder. */
  private static Path folder() {
    for (Item i : DownloadList.items()) {
      if (i.path != null && Path.of(i.path).getParent() != null) return Path.of(i.path).getParent();
    }
    return Downloads.defaultFolder();
  }

  @Override
  public Dimension getPreferredSize() {
    return new Dimension(JBUI.scale(PANEL_WIDTH), super.getPreferredSize().height);
  }

  /** One download: icon, name, status line, progress bar while it runs, its links on the right. */
  private static final class Row extends JPanel {
    final Item item;
    private final JBLabel name = new JBLabel();
    private final JBLabel status = new JBLabel();
    private final JProgressBar bar = new JProgressBar(0, 1000);
    private final ActionLink cancel;
    private final ActionLink open;
    private final ActionLink reveal;

    Row(Item item, Consumer<Path> opener) {
      super(new BorderLayout(JBUI.scale(8), 0));
      this.item = item;
      setBorder(JBUI.Borders.empty(6, 0));
      JBLabel icon = new JBLabel(FileTypeManager.getInstance().getFileTypeByFileName(item.name).getIcon());
      icon.setVerticalAlignment(JBLabel.TOP);
      icon.setBorder(JBUI.Borders.emptyTop(1));
      add(icon, BorderLayout.WEST);

      JPanel text = new JPanel();
      text.setLayout(new BoxLayout(text, BoxLayout.Y_AXIS));
      name.setAlignmentX(0f);
      status.setAlignmentX(0f);
      bar.setAlignmentX(0f);
      status.setFont(JBUI.Fonts.smallFont());
      text.add(name);
      text.add(Box.createVerticalStrut(JBUI.scale(2)));
      text.add(status);
      text.add(Box.createVerticalStrut(JBUI.scale(4)));
      text.add(bar);
      add(text, BorderLayout.CENTER);

      cancel = new ActionLink("Cancel", (ActionListener) e -> item.cancel());
      open = new ActionLink("Open", (ActionListener) e -> { if (item.path != null) opener.accept(Path.of(item.path)); });
      reveal = new ActionLink(RevealFileAction.getActionName(), (ActionListener) e -> {
        if (item.path != null) RevealFileAction.openFile(Path.of(item.path));
      });
      JPanel links = new JPanel();
      links.setLayout(new BoxLayout(links, BoxLayout.Y_AXIS));
      for (ActionLink l : List.of(cancel, open, reveal)) {
        l.setAlignmentX(1f);
        links.add(l);
      }
      add(links, BorderLayout.EAST);
      update();
    }

    void update() {
      Phase phase = item.phase;
      String file = item.path != null ? Path.of(item.path).getFileName().toString() : item.name;
      name.setText(file);
      name.setToolTipText(item.path != null ? item.path : item.url);
      name.setForeground(phase == Phase.DONE || phase == Phase.DOWNLOADING ? UIUtil.getLabelForeground()
          : UIUtil.getContextHelpForeground());
      status.setText(item.statusText());
      status.setIcon(phase == Phase.FAILED ? AllIcons.General.Error : null);
      status.setForeground(phase == Phase.FAILED ? JBColor.RED : UIUtil.getContextHelpForeground());
      bar.setVisible(phase == Phase.DOWNLOADING);
      double f = DownloadEvents.fraction(item.received, item.total);
      bar.setIndeterminate(f < 0);
      if (f >= 0) bar.setValue((int) Math.round(f * 1000));
      cancel.setVisible(item.canCancel());
      boolean saved = phase == Phase.DONE && item.path != null && Files.exists(Path.of(item.path));
      open.setVisible(saved);
      reveal.setVisible(saved);
      if (phase == Phase.DONE && !saved) status.setText(item.statusText() + " · moved or deleted");
    }

    @Override
    public Dimension getMaximumSize() {
      return new Dimension(Integer.MAX_VALUE, getPreferredSize().height);
    }

    @Override
    public Dimension getPreferredSize() {
      // the name is cut off (…) rather than widening the panel
      Dimension d = super.getPreferredSize();
      return new Dimension(Math.min(d.width, JBUI.scale(PANEL_WIDTH - 20)), d.height);
    }
  }
}
