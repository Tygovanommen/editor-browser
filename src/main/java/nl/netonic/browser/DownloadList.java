package nl.netonic.browser;

import com.intellij.openapi.Disposable;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.util.Disposer;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import nl.netonic.browser.core.DownloadEvents;
import nl.netonic.browser.core.DownloadEvents.Phase;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

/**
 * This IDE session's downloads, newest first, shared by every browser tab's Downloads button and panel (as a
 * browser window's downloads are). Not saved. Items are written on CEF's thread ({@link Downloads}); listeners
 * run on the EDT, at most once per EDT turn however many progress events came in.
 */
public final class DownloadList {
  /** Finished downloads beyond this many are dropped from the list (the files stay). */
  private static final int MAX = 8;
  private static final List<Item> ITEMS = new CopyOnWriteArrayList<>();
  private static final List<Runnable> LISTENERS = new CopyOnWriteArrayList<>();
  private static final AtomicBoolean PENDING = new AtomicBoolean();
  /** A download finished (or failed) since a Downloads panel was last open: the button shows a dot. */
  private static volatile @Nullable Phase unseen;

  private DownloadList() {}

  /** One download. {@code cancel} is null when it can't be cancelled from here (finished, or its tab closed). */
  public static final class Item {
    public final String guid;
    public final String name;
    public final String url;
    public volatile Phase phase = Phase.DOWNLOADING;
    public volatile long received;
    public volatile long total;
    /** The saved file; Chromium reports it when the download completes. */
    public volatile @Nullable String path;
    volatile @Nullable Runnable cancel;

    Item(String guid, String name, String url) {
      this.guid = guid;
      this.name = name;
      this.url = url;
    }

    public String statusText() {
      return DownloadEvents.statusText(phase, received, total);
    }

    public boolean canCancel() {
      return phase == Phase.DOWNLOADING && cancel != null;
    }

    public void cancel() {
      Runnable c = cancel;
      if (phase == Phase.DOWNLOADING && c != null) c.run();
    }
  }

  public static List<Item> items() {
    return List.copyOf(ITEMS);
  }

  static void add(Item item) {
    ITEMS.addFirst(item);
    int finished = 0;
    for (Item i : List.copyOf(ITEMS)) {
      if (i.phase != Phase.DOWNLOADING && ++finished > MAX) ITEMS.remove(i);
    }
    changed();
  }

  /** Drops the finished downloads from the list (Clear List in the panel). */
  public static void clearFinished() {
    ITEMS.removeIf(i -> i.phase != Phase.DOWNLOADING);
    unseen = null;
    changed();
  }

  static void finished(Item item) {
    if (item.phase == Phase.DONE || item.phase == Phase.FAILED) {
      unseen = unseen == Phase.FAILED ? Phase.FAILED : item.phase;
    }
    changed();
  }

  /** DONE / FAILED while nobody looked at the panel, else null. */
  static @Nullable Phase unseen() {
    return unseen;
  }

  /** A Downloads panel is showing the list. */
  static void seen() {
    if (unseen == null) return;
    unseen = null;
    changed();
  }

  /** Progress of the running downloads together: 0..1, -1 when none runs or no size is known. */
  static double progress() {
    long received = 0;
    long total = 0;
    boolean running = false;
    for (Item i : ITEMS) {
      if (i.phase != Phase.DOWNLOADING) continue;
      running = true;
      if (i.total > 0) {
        received += i.received;
        total += i.total;
      }
    }
    return running ? DownloadEvents.fraction(received, total) : -1;
  }

  static boolean running() {
    for (Item i : ITEMS) if (i.phase == Phase.DOWNLOADING) return true;
    return false;
  }

  /** Runs {@code listener} on the EDT after changes, until {@code parent} is disposed. */
  static void addListener(@NotNull Runnable listener, @NotNull Disposable parent) {
    LISTENERS.add(listener);
    Disposer.register(parent, () -> LISTENERS.remove(listener));
  }

  static void changed() {
    if (!PENDING.compareAndSet(false, true)) return;
    ApplicationManager.getApplication().invokeLater(() -> {
      PENDING.set(false);
      for (Runnable l : LISTENERS) l.run();
    });
  }
}
