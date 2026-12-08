package nl.netonic.browser.core;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.function.ToIntFunction;

/**
 * The link preview in the page's bottom-left corner (Chromium's status message: the URL of the link under the
 * mouse), as a browser shows it. Pure JDK.
 */
public final class StatusText {
  private StatusText() {}

  /**
   * The text to show for Chromium's status message, or null to hide the bubble. Percent-escaped UTF-8 that
   * stands for non-ASCII letters is shown as those letters ({@code /caf%C3%A9} → {@code /café}), as browsers do;
   * escaped ASCII ({@code %20}, {@code %2F}) stays escaped, so the text still says which URL it is.
   */
  public static String display(String status) {
    if (status == null) return null;
    String s = status.strip();
    if (s.isEmpty()) return null;
    return decodeNonAscii(s);
  }

  /**
   * {@code text} cut to fit {@code maxWidth} (as measured by {@code width}): the start (scheme, host) and the end
   * (the file name, the query) kept, "…" in between. The whole text when it fits; "…" alone when nothing else does.
   */
  public static String elide(String text, int maxWidth, ToIntFunction<String> width) {
    if (text == null || text.isEmpty()) return "";
    if (width.applyAsInt(text) <= maxWidth) return text;
    int lo = 0, hi = text.length() - 1; // the number of characters kept: lo always fits
    while (lo < hi) {
      int mid = (lo + hi + 1) / 2;
      if (width.applyAsInt(cut(text, mid)) <= maxWidth) lo = mid;
      else hi = mid - 1;
    }
    return cut(text, lo);
  }

  /** {@code keep} characters of {@code text}: two thirds from the start, a third from the end, "…" between. */
  static String cut(String text, int keep) {
    int tail = keep / 3;
    int head = keep - tail;
    // don't split a surrogate pair
    if (head > 0 && Character.isHighSurrogate(text.charAt(head - 1))) head--;
    int from = text.length() - tail;
    if (tail > 0 && from < text.length() && Character.isLowSurrogate(text.charAt(from))) from++;
    return text.substring(0, head) + "…" + text.substring(from);
  }

  /** Replaces each run of %XX escapes that decodes to valid UTF-8 with only non-ASCII characters. */
  static String decodeNonAscii(String s) {
    if (s.indexOf('%') < 0) return s;
    StringBuilder out = new StringBuilder(s.length());
    int i = 0;
    while (i < s.length()) {
      if (s.charAt(i) != '%' || hexByte(s, i) < 0x80) {
        out.append(s.charAt(i++));
        continue;
      }
      // a run of escaped bytes of 0x80 and up (UTF-8 continuation / lead bytes)
      int start = i;
      ByteBuffer bytes = ByteBuffer.allocate(s.length() / 3 + 1);
      while (i < s.length() && s.charAt(i) == '%' && hexByte(s, i) >= 0x80) {
        bytes.put((byte) hexByte(s, i));
        i += 3;
      }
      bytes.flip();
      try {
        String decoded = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(bytes).toString();
        boolean visible = decoded.codePoints().noneMatch(cp -> Character.isISOControl(cp)
            || Character.getType(cp) == Character.FORMAT || Character.isWhitespace(cp) || Character.isSpaceChar(cp));
        out.append(visible ? decoded : s, visible ? 0 : start, visible ? decoded.length() : i);
      } catch (CharacterCodingException e) {
        out.append(s, start, i);
      }
    }
    return out.toString();
  }

  /** The byte of the escape {@code %XX} at {@code i}, or -1 when it isn't one. */
  private static int hexByte(String s, int i) {
    if (i + 2 >= s.length()) return -1;
    int hi = Character.digit(s.charAt(i + 1), 16), lo = Character.digit(s.charAt(i + 2), 16);
    return hi < 0 || lo < 0 ? -1 : hi * 16 + lo;
  }
}
