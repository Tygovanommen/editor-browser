package nl.netonic.browser;

import com.intellij.ide.BrowserUtil;
import com.intellij.ide.actions.RevealFileAction;
import com.intellij.notification.NotificationAction;
import com.intellij.notification.NotificationGroupManager;
import com.intellij.notification.NotificationType;
import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.fileEditor.OpenFileDescriptor;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.text.StringUtil;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import javax.swing.Timer;
import nl.netonic.browser.DownloadList.Item;
import nl.netonic.browser.core.DownloadEvents;
import nl.netonic.browser.core.DownloadEvents.Phase;
import nl.netonic.browser.core.DownloadEvents.State;
import nl.netonic.browser.core.Js;
import org.cef.browser.CefDevToolsClient;
import org.jetbrains.annotations.NotNull;

/**
 * Follows the downloads of one browser tab into the {@link DownloadList} (the tab's Downloads button and panel).
 * Chromium saves them by itself (the Downloads folder, "name (1).ext"), but silently: JCEF's out-of-process mode
 * never calls a {@code CefDownloadHandler}. The DevTools protocol does report them ({@link DownloadEvents}).
 * Events arrive on CEF's thread. A balloon says a download finished only when its tab isn't showing.
 */
final class Downloads implements CefDevToolsClient.EventListener, Disposable {
  static final String NOTIFICATION_GROUP = "Editor Browser Downloads";
  /** Chromium confirms a cancel with a "canceled" event; after this long without one the item says cancelled. */
  private static final int CANCEL_TIMEOUT_MS = 5000;

  private final Project project;
  /** A DevTools protocol call on the tab's page ({@code BrowserEditor.devTools}). */
  private final BiFunction<String, String, CompletableFuture<String>> devTools;
  /** The tab is on screen (selected, in a showing window). EDT. */
  private final BooleanSupplier tabShowing;
  /** A download of this tab started: the tab opens its panel. EDT. */
  private final Consumer<Item> started;
  /** This tab's downloads still running, by guid. */
  private final Map<String, Item> running = new ConcurrentHashMap<>();
  /** The DevTools client the events come from (see {@link #attach}). */
  private volatile CefDevToolsClient client;
  private volatile boolean disposed;

  Downloads(@NotNull Project project, @NotNull BiFunction<String, String, CompletableFuture<String>> devTools,
      @NotNull BooleanSupplier tabShowing, @NotNull Consumer<Item> started) {
    this.project = project;
    this.devTools = devTools;
    this.tabShowing = tabShowing;
    this.started = started;
  }

  /**
   * Asks the tab's page for download events (once per DevTools client; the setting outlives navigations). Chromium
   * applies it but never answers the call on a page's DevTools client, so the reply isn't waited for.
   */
  void attach(CefDevToolsClient devToolsClient) {
    if (devToolsClient == null || devToolsClient == client || disposed) return;
    client = devToolsClient;
    devToolsClient.addEventListener(this);
    devTools.apply("Browser.setDownloadBehavior", DownloadEvents.BEHAVIOR_PARAMS);
  }

  @Override
  public void onEvent(String method, String params) {
    if (disposed) return;
    if (DownloadEvents.WILL_BEGIN.equals(method)) {
      DownloadEvents.Begin begin = DownloadEvents.begin(params);
      if (begin == null || running.containsKey(begin.guid())) return;
      String name = begin.suggestedFilename().isBlank() ? "file" : begin.suggestedFilename();
      Item item = new Item(begin.guid(), name, begin.url());
      item.cancel = () -> cancel(item);
      running.put(item.guid, item);
      DownloadList.add(item);
      ApplicationManager.getApplication().invokeLater(() -> started.accept(item), project.getDisposed());
    } else if (DownloadEvents.PROGRESS.equals(method)) {
      DownloadEvents.Progress p = DownloadEvents.progress(params);
      Item item = p == null ? null : running.get(p.guid());
      if (item == null) return;
      item.received = p.received();
      item.total = p.total();
      if (p.filePath() != null && !p.filePath().isBlank()) item.path = p.filePath();
      if (p.state() == State.IN_PROGRESS) {
        DownloadList.changed();
        return;
      }
      boolean byUser = item.cancel == null; // cancel() clears it
      finish(item, p.state() == State.COMPLETED ? Phase.DONE : byUser ? Phase.CANCELLED : Phase.FAILED);
    }
  }

  /** The panel's Cancel. EDT. */
  private void cancel(Item item) {
    item.cancel = null;
    DownloadList.changed();
    devTools.apply("Browser.cancelDownload", "{\"guid\":" + Js.string(item.guid) + "}");
    Timer timer = new Timer(CANCEL_TIMEOUT_MS, e -> {
      if (item.phase == Phase.DOWNLOADING) finish(item, Phase.CANCELLED);
    });
    timer.setRepeats(false);
    timer.start();
  }

  private void finish(Item item, Phase phase) {
    synchronized (item) {
      if (item.phase != Phase.DOWNLOADING) return;
      item.phase = phase;
      item.cancel = null;
    }
    running.remove(item.guid);
    DownloadList.finished(item);
    if (phase == Phase.DONE || phase == Phase.FAILED) {
      ApplicationManager.getApplication().invokeLater(() -> {
        if (!tabShowing.getAsBoolean()) notifyFinished(item);
      }, project.getDisposed());
    }
  }

  /** The tab closed: its events stop, so its running downloads can't be followed any more. */
  @Override
  public void dispose() {
    disposed = true;
    CefDevToolsClient c = client;
    if (c != null) c.removeEventListener(this);
    for (Item item : running.values()) finish(item, Phase.TAB_CLOSED);
  }

  /** The balloon for a download that finished while its tab wasn't showing. */
  private void notifyFinished(Item item) {
    if (project.isDisposed()) return;
    var group = NotificationGroupManager.getInstance().getNotificationGroup(NOTIFICATION_GROUP);
    if (item.phase == Phase.DONE && item.path != null) {
      Path path = Path.of(item.path);
      var n = group.createNotification("Downloaded " + StringUtil.escapeXmlEntities(path.getFileName().toString()),
          StringUtil.escapeXmlEntities(item.statusText() + " · " + location(path.getParent())), NotificationType.INFORMATION);
      n.addAction(NotificationAction.createSimpleExpiring("Open", () -> open(project, path)));
      n.addAction(NotificationAction.createSimple(RevealFileAction.getActionName(), () -> RevealFileAction.openFile(path)));
      n.notify(project);
    } else if (item.phase == Phase.FAILED) {
      group.createNotification("Download failed: " + StringUtil.escapeXmlEntities(item.name),
          StringUtil.escapeXmlEntities(StringUtil.shortenTextWithEllipsis(item.url, 80, 20)), NotificationType.WARNING)
          .notify(project);
    }
  }

  /** "~/Downloads" for a folder in the home folder. */
  static String location(Path dir) {
    if (dir == null) return "";
    Path home = Path.of(System.getProperty("user.home"));
    if (dir.equals(home)) return "~";
    return dir.startsWith(home) ? "~/" + home.relativize(dir).toString().replace('\\', '/') : dir.toString();
  }

  /**
   * Open of a saved download: a PDF in its own PhpStorm tab ({@link PdfEditorProvider}) while
   * {@link BrowserStore#isOpenPdfFiles()} is on, anything else (or a PDF with the setting off) in the system's app.
   * EDT. True when it opened in the IDE.
   */
  static boolean open(@NotNull Project project, @NotNull Path path) {
    if (!project.isDisposed() && BrowserStore.getInstance().isOpenPdfFiles()) {
      // the Downloads folder is outside the project: the VFS may not know the file yet
      VirtualFile file = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path);
      if (PdfEditorProvider.applies(file)) {
        new OpenFileDescriptor(project, file).navigateInEditor(project, true);
        return true;
      }
    }
    BrowserUtil.open(path.toString());
    return false;
  }

  /** Chromium's default download folder. */
  static Path defaultFolder() {
    return Path.of(System.getProperty("user.home"), "Downloads");
  }
}
