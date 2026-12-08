package nl.netonic.browser;

import com.intellij.ui.JBColor;
import com.intellij.util.ui.JBUI;
import java.awt.Dimension;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import javax.swing.JComponent;
import javax.swing.Timer;
import nl.netonic.browser.core.StatusText;
import org.jetbrains.annotations.Nullable;

/**
 * The link preview over the page's bottom-left corner, as browsers show it: the URL of the link under the mouse
 * (Chromium's status message). It moves to the bottom-right corner while the mouse is near it, is at most a third
 * of the page wide (the URL cut in the middle) and widens to the page after {@link #EXPAND_MS} on the same link.
 * Has no mouse listeners, so the mouse goes through it to the page. UI thread only.
 */
final class StatusBubble extends JComponent {
  /** Hovering one link this long shows its whole URL (up to the page's width), as Chrome does. */
  private static final int EXPAND_MS = 1600;
  /** Between two links Chromium reports "no link" first: hiding a moment later keeps the bubble from flickering. */
  private static final int HIDE_MS = 150;

  private final Runnable relayout;
  private @Nullable String text;
  /** Painted at the bottom-right corner (set by the last layout). */
  private boolean right;
  /** Where the mouse is, in the parent's coordinates; null when it isn't over the page. */
  private @Nullable Point mouse;
  private boolean expanded;
  private final Timer hideTimer;
  private final Timer expandTimer;

  /** {@code relayout}: lays the bubble out again in its parent (its size and corner changed). */
  StatusBubble(Runnable relayout) {
    this.relayout = relayout;
    setOpaque(false);
    setVisible(false);
    setFont(JBUI.Fonts.smallFont());
    hideTimer = new Timer(HIDE_MS, e -> {
      text = null;
      expanded = false;
      setVisible(false);
    });
    hideTimer.setRepeats(false);
    expandTimer = new Timer(EXPAND_MS, e -> {
      expanded = true;
      relayout.run();
    });
    expandTimer.setRepeats(false);
  }

  /** Chromium's status message: a link's URL to show, or empty / null to hide the bubble. */
  void setStatus(@Nullable String status) {
    String shown = StatusText.display(status);
    if (shown == null) {
      expandTimer.stop();
      if (isVisible()) hideTimer.restart();
      return;
    }
    hideTimer.stop();
    if (shown.equals(text) && isVisible()) return;
    text = shown;
    expanded = false;
    expandTimer.restart();
    setVisible(true);
    relayout.run();
    repaint();
  }

  /** The mouse left the page: hides the bubble a moment later (Chromium may not say there is no link any more). */
  void mouseLeft() {
    mouse = null;
    setStatus(null);
  }

  /** Hides it now, e.g. when the mouse left the page or a new page loads. */
  void clear() {
    hideTimer.stop();
    expandTimer.stop();
    text = null;
    expanded = false;
    setVisible(false);
  }

  /** The text shown, or null; for the sandbox's {@code state}. */
  @Nullable String text() {
    return isVisible() ? text : null;
  }

  /**
   * The mouse moved to ({@code x}, {@code y}) in the parent's coordinates over {@code page}: the bubble goes to
   * the bottom-right corner while the mouse is near the bottom-left one, and back when it isn't.
   */
  void mouseAt(int x, int y, Rectangle page) {
    mouse = new Point(x, y);
    if (isVisible() && atRight(page) != right) relayout.run();
  }

  /**
   * Where it goes over {@code page} (the page component's bounds in the parent): the bottom-left corner, or the
   * bottom-right one when the mouse is near the bottom-left one (also when the bubble appears there: the link
   * under the mouse is in that corner).
   */
  Rectangle bounds(Rectangle page) {
    right = atRight(page);
    return bounds(page, right);
  }

  private boolean atRight(Rectangle page) {
    if (mouse == null) return false;
    Rectangle left = bounds(page, false);
    int margin = JBUI.scale(8);
    left.grow(margin, margin);
    return left.contains(mouse);
  }

  private Rectangle bounds(Rectangle page, boolean atRight) {
    FontMetrics fm = getFontMetrics(getFont());
    Dimension pad = padding();
    int h = fm.getHeight() + 2 * pad.height;
    int full = (text == null ? 0 : fm.stringWidth(text)) + 2 * pad.width;
    int max = expanded ? page.width : Math.max(page.width / 3, Math.min(JBUI.scale(320), page.width));
    int w = Math.min(full, max);
    int x = atRight ? page.x + page.width - w : page.x;
    return new Rectangle(x, page.y + page.height - h, w, h);
  }

  private static Dimension padding() {
    return new Dimension(JBUI.scale(6), JBUI.scale(3));
  }

  @Override
  protected void paintComponent(Graphics g) {
    if (text == null) return;
    Graphics2D g2 = (Graphics2D) g.create();
    try {
      g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      int w = getWidth(), h = getHeight(), arc = JBUI.scale(8);
      // one rounded corner, the one that points into the page (top-right at the left, top-left at the right)
      int x = right ? 0 : -arc;
      g2.setColor(JBColor.namedColor("ToolTip.background", new JBColor(0xF7F7F7, 0x3C3F41)));
      g2.fillRoundRect(x, 0, w + arc, h + arc, arc, arc);
      g2.setColor(JBColor.namedColor("ToolTip.borderColor", JBColor.border()));
      g2.drawRoundRect(x, 0, w + arc - 1, h + arc, arc, arc);
      g2.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g2.setFont(getFont());
      g2.setColor(JBColor.namedColor("ToolTip.foreground", JBColor.foreground()));
      FontMetrics fm = g2.getFontMetrics();
      Dimension pad = padding();
      String shown = StatusText.elide(text, w - 2 * pad.width, fm::stringWidth);
      g2.drawString(shown, pad.width, pad.height + fm.getAscent());
    } finally {
      g2.dispose();
    }
  }

  void dispose() {
    hideTimer.stop();
    expandTimer.stop();
  }
}
