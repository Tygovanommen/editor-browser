package nl.netonic.browser.core;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * The DevTools protocol's download events ({@code Browser.setDownloadBehavior} with {@code eventsEnabled}):
 * {@code Browser.downloadWillBegin} and {@code Browser.downloadProgress}, read from their JSON parameters.
 */
public final class DownloadEvents {
  public static final String WILL_BEGIN = "Browser.downloadWillBegin";
  public static final String PROGRESS = "Browser.downloadProgress";
  /** Keeps Chromium's own handling (the Downloads folder, "name (1).ext"), and reports each download's progress. */
  public static final String BEHAVIOR_PARAMS = "{\"behavior\":\"default\",\"eventsEnabled\":true}";

  private DownloadEvents() {}

  public enum State { IN_PROGRESS, COMPLETED, CANCELED }

  public record Begin(String guid, String url, String suggestedFilename) {}

  /** {@code filePath} is only there once completed; {@code total} is 0 when the server didn't say. */
  public record Progress(String guid, long total, long received, State state, String filePath) {}

  /** A {@code downloadWillBegin} event's parameters, or null when they aren't one. */
  public static Begin begin(String json) {
    Map<String, String> p = flatObject(json);
    String guid = p.get("guid");
    if (guid == null) return null;
    return new Begin(guid, p.getOrDefault("url", ""), p.getOrDefault("suggestedFilename", ""));
  }

  /** A {@code downloadProgress} event's parameters, or null when they aren't one. */
  public static Progress progress(String json) {
    Map<String, String> p = flatObject(json);
    String guid = p.get("guid");
    String state = p.get("state");
    if (guid == null || state == null) return null;
    State s = switch (state) {
      case "completed" -> State.COMPLETED;
      case "canceled" -> State.CANCELED;
      default -> State.IN_PROGRESS;
    };
    return new Progress(guid, number(p.get("totalBytes")), number(p.get("receivedBytes")), s, p.get("filePath"));
  }

  /** Where a download is, as the Downloads panel shows it. */
  public enum Phase { DOWNLOADING, DONE, CANCELLED, FAILED, TAB_CLOSED }

  /** The line under a download's name in the Downloads panel. */
  public static String statusText(Phase phase, long received, long total) {
    return switch (phase) {
      case DOWNLOADING -> received <= 0 && total <= 0 ? "Starting…"
          : total > 0 ? size(received) + " of " + size(total) : size(received);
      case DONE -> size(Math.max(received, total));
      case CANCELLED -> "Cancelled";
      case FAILED -> "Failed";
      case TAB_CLOSED -> "Its tab was closed; it may still finish in Downloads";
    };
  }

  /** 0..1, or -1 when the size isn't known (the server didn't say). */
  public static double fraction(long received, long total) {
    return total > 0 ? Math.max(0, Math.min(1, (double) received / total)) : -1;
  }

  /** "512 B", "1.5 KB", "23 MB", "1.2 GB" (1024-based, as Chrome shows them). */
  public static String size(long bytes) {
    if (bytes < 1024) return bytes + " B";
    String[] units = {"KB", "MB", "GB", "TB"};
    double v = bytes;
    int u = -1;
    do {
      v /= 1024;
      u++;
    } while (Math.round(v) >= 1024 && u < units.length - 1); // 1023.98 KB is "1.0 MB", not "1024 KB"
    return (v < 10 ? String.format(Locale.ROOT, "%.1f", v) : String.format(Locale.ROOT, "%.0f", v)) + " " + units[u];
  }

  private static long number(String s) {
    if (s == null) return 0;
    try {
      return (long) Double.parseDouble(s);
    } catch (NumberFormatException e) {
      return 0;
    }
  }

  /**
   * The top-level members of a JSON object whose values are strings, numbers, booleans or null, as text (strings
   * unescaped); nested objects / arrays are skipped. Malformed input gives what was read up to there.
   */
  static Map<String, String> flatObject(String json) {
    Map<String, String> out = new LinkedHashMap<>();
    if (json == null) return out;
    int[] pos = {json.indexOf('{') + 1};
    if (pos[0] == 0) return out;
    while (true) {
      skipSpace(json, pos);
      if (pos[0] >= json.length() || json.charAt(pos[0]) != '"') return out;
      String key = string(json, pos);
      skipSpace(json, pos);
      if (key == null || pos[0] >= json.length() || json.charAt(pos[0]) != ':') return out;
      pos[0]++;
      skipSpace(json, pos);
      if (pos[0] >= json.length()) return out;
      char c = json.charAt(pos[0]);
      if (c == '"') {
        String value = string(json, pos);
        if (value == null) return out;
        out.put(key, value);
      } else if (c == '{' || c == '[') {
        if (!skipNested(json, pos)) return out;
      } else {
        int start = pos[0];
        while (pos[0] < json.length() && ",}] \t\r\n".indexOf(json.charAt(pos[0])) < 0) pos[0]++;
        String value = json.substring(start, pos[0]);
        if (!value.equals("null")) out.put(key, value);
      }
      skipSpace(json, pos);
      if (pos[0] >= json.length() || json.charAt(pos[0]) != ',') return out;
      pos[0]++;
    }
  }

  private static void skipSpace(String s, int[] pos) {
    while (pos[0] < s.length() && Character.isWhitespace(s.charAt(pos[0]))) pos[0]++;
  }

  /** The string literal at {@code pos} (which is on its opening quote), unescaped; null when unterminated. */
  private static String string(String s, int[] pos) {
    StringBuilder sb = new StringBuilder();
    int i = pos[0] + 1;
    while (i < s.length()) {
      char c = s.charAt(i++);
      if (c == '"') {
        pos[0] = i;
        return sb.toString();
      }
      if (c != '\\') {
        sb.append(c);
        continue;
      }
      if (i >= s.length()) return null;
      char e = s.charAt(i++);
      switch (e) {
        case 'b' -> sb.append('\b');
        case 'f' -> sb.append('\f');
        case 'n' -> sb.append('\n');
        case 'r' -> sb.append('\r');
        case 't' -> sb.append('\t');
        case 'u' -> {
          if (i + 4 > s.length()) return null;
          try {
            sb.append((char) Integer.parseInt(s.substring(i, i + 4), 16));
          } catch (NumberFormatException ex) {
            return null;
          }
          i += 4;
        }
        default -> sb.append(e); // \" \\ \/
      }
    }
    return null;
  }

  /** Skips the object / array at {@code pos}, strings inside included; false when it doesn't end. */
  private static boolean skipNested(String s, int[] pos) {
    int depth = 0;
    int i = pos[0];
    while (i < s.length()) {
      char c = s.charAt(i);
      if (c == '"') {
        int[] p = {i};
        if (string(s, p) == null) return false;
        i = p[0];
        continue;
      }
      if (c == '{' || c == '[') depth++;
      else if (c == '}' || c == ']') {
        depth--;
        if (depth == 0) {
          pos[0] = i + 1;
          return true;
        }
      }
      i++;
    }
    return false;
  }
}
