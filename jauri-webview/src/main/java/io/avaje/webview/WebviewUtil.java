/**
 * MIT LICENSE
 *
 * <p>Copyright (c) 2024 Alex Bowles @ Casterlabs
 *
 * <p>Permission is hereby granted, free of charge, to any person obtaining a copy of this software
 * and associated documentation files (the "Software"), to deal in the Software without restriction,
 * including without limitation the rights to use, copy, modify, merge, publish, distribute,
 * sublicense, and/or sell copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * <p>The above copyright notice and this permission notice shall be included in all copies or
 * substantial portions of the Software.
 *
 * <p>THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING
 * BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 * NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
 * DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
 */
package io.avaje.webview;

import module java.base;

import module org.jspecify;

import io.avaje.webview.windows.Win32WebView;

final class WebviewUtil {

  /** Allowed shape of an app scheme. */
  private static final Pattern SCHEME = Pattern.compile("[a-z][a-z0-9-]{0,31}");

  /** Schemes that the engines handle themselves and an app scheme must not shadow. */
  private static final Set<String> RESERVED_SCHEMES =
      Set.of(
          "http", "https", "file", "ftp", "ws", "wss", "data", "blob", "about", "javascript",
          "mailto", "resource", "chrome", "edge", "view-source", "webkit", "applewebdata");

  /** App schemes work where the platform webview implements {@code registerAssets}. */
  static boolean assetsSupported() {
    final var os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    return os.contains("linux") || os.contains("win") || os.contains("mac");
  }

  /**
   * Tells whether the platform draws {@code backdrop}; {@code NONE} and {@code AUTO} always count,
   * as {@code AUTO} falls back to no material.
   */
  static boolean backdropSupported(Backdrop backdrop) {
    java.util.Objects.requireNonNull(backdrop, "backdrop");
    return switch (backdrop) {
      case NONE, AUTO -> true;
      case MICA, MICA_ALT, ACRYLIC ->
          Platform.current() == Platform.WINDOWS
              && io.avaje.webview.windows.Win32WebView.backdropSupported(backdrop);
      case SIDEBAR, WINDOW_BACKGROUND, UNDER_WINDOW, HUD, POPOVER ->
          Platform.current() == Platform.MACOS;
    };
  }

  /** The material {@link Backdrop#AUTO} stands for here, or {@code NONE} if there is none. */
  static Backdrop bestBackdrop() {
    return switch (Platform.current()) {
      case WINDOWS -> backdropSupported(Backdrop.MICA) ? Backdrop.MICA : Backdrop.NONE;
      case MACOS -> Backdrop.WINDOW_BACKGROUND;
      case LINUX, OTHER -> Backdrop.NONE;
    };
  }

  /**
   * Picks the material to show from a list of wishes: the first the system supports. {@code AUTO}
   * stands for the best material of the platform and is skipped where there is none. A plain {@code
   * NONE} ends the search with no material.
   *
   * @param first the first wish
   * @param fallbacks the wishes after it, in order
   * @return the material to show, {@code NONE} if the system supports none of them
   */
  static Backdrop pickBackdrop(Backdrop first, Backdrop... fallbacks) {
    java.util.Objects.requireNonNull(first, "backdrop");
    for (final var fallback : fallbacks) {
      java.util.Objects.requireNonNull(fallback, "backdrop");
    }
    var wish = first;
    var next = 0;
    for (; ; ) {
      if (wish == Backdrop.NONE) {
        return Backdrop.NONE;
      }
      final var candidate = wish == Backdrop.AUTO ? bestBackdrop() : wish;
      if (candidate != Backdrop.NONE && backdropSupported(candidate)) {
        return candidate;
      }
      if (next >= fallbacks.length) {
        return Backdrop.NONE;
      }
      wish = fallbacks[next++];
    }
  }

  /** Returns the origin the pages of an app scheme are loaded from. */
  static String assetOrigin(String scheme) {
    final var os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    if (os.contains("win")) {
      return "https://" + scheme + ".localhost";
    }
    return scheme + "://localhost";
  }

  /** Validates and normalises an app scheme. */
  static String checkScheme(String scheme) {
    if (scheme == null || !SCHEME.matcher(scheme).matches() || RESERVED_SCHEMES.contains(scheme)) {
      throw new IllegalArgumentException("Invalid app scheme: " + scheme);
    }
    return scheme;
  }

  /**
   * Opens a web or mail link with whatever app the operating system uses for it.
   *
   * @param uri a {@code file:} URI or a resource URI
   */
  static void openExternal(URI uri) {
    final var scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
    if (!scheme.equals("http") && !scheme.equals("https") && !scheme.equals("mailto")) {
      throw new IllegalArgumentException("Only http, https and mailto URIs can be opened: " + uri);
    }
    final var os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    if (os.contains("win")) {
      Win32WebView.openExternal(uri.toString());
      return;
    }
    final var command = os.contains("mac") ? "open" : "xdg-open";
    try {
      // The URI goes in as a single argument with no shell in between, so it can't add commands.
      new ProcessBuilder(command, uri.toString())
          .redirectOutput(ProcessBuilder.Redirect.DISCARD)
          .redirectError(ProcessBuilder.Redirect.DISCARD)
          .start();
    } catch (final IOException e) {
      throw new UncheckedIOException("Could not run " + command + " for " + uri, e);
    }
  }

  /** Returns a stack trace as a string. */
  static String getExceptionStack(@NonNull Throwable e) {
    final var sw = new StringWriter();
    final var pw = new PrintWriter(sw);

    e.printStackTrace(pw);

    final var out = sw.toString();

    pw.flush();
    pw.close();
    sw.flush();

    // Strip the trailing line break; its length depends on the platform (\n or \r\n).
    return out.stripTrailing().replace("\r", "");
  }

  /** Escapes a string for use inside a JSON string literal. */
  static String jsonEscape(@NonNull String input) {
    final var chars = input.toCharArray();

    final var output = new StringBuilder();

    for (final char ch : chars) {
      switch (ch) {
        case 0 -> output.append("\\u0000");
        case '\n' -> output.append("\\n");
        case '\t' -> output.append("\\t");
        case '\r' -> output.append("\\r");
        case '\\' -> output.append("\\\\");
        case '"' -> output.append("\\\"");
        case '\b' -> output.append("\\b");
        case '\f' -> output.append("\\f");
        default -> {
          // Remaining control characters are invalid raw in JSON strings, so JSON.parse would fail.
          if (ch < 0x20 || ch > 127) {
            output.append("\\u").append(String.format("%04x", (int) ch));
          } else {
            output.append(ch);
          }
        }
      }
    }

    return output.toString();
  }

  /**
   * Decodes a JSON value into plain text. A string literal loses its quotes and escapes; anything
   * else comes back as written.
   *
   * @param json the raw message the page posted
   */
  static String jsonUnescape(@NonNull String json) {
    if (json.length() < 2 || json.charAt(0) != '"' || json.charAt(json.length() - 1) != '"') {
      return json;
    }
    final var output = new StringBuilder();
    final var end = json.length() - 1;
    for (var i = 1; i < end; i++) {
      final var ch = json.charAt(i);
      if (ch != '\\' || i + 1 >= end) {
        output.append(ch);
        continue;
      }
      final var next = json.charAt(++i);
      switch (next) {
        case 'n' -> output.append('\n');
        case 't' -> output.append('\t');
        case 'r' -> output.append('\r');
        case 'b' -> output.append('\b');
        case 'f' -> output.append('\f');
        case 'u' -> {
          if (i + 4 < end) {
            output.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
            i += 4;
          }
        }
        default -> output.append(next);
      }
    }
    return output.toString();
  }

  /** Replaces characters that break the JSON transport with escapes. */
  static String forceSafeChars(@NonNull String input) {
    final var chars = input.toCharArray();

    final var output = new StringBuilder();

    for (final char ch : chars) {
      if (ch == 0) {
        output.append("\\u0000");
      } else if (ch > 127) {
        output.append("\\u").append(String.format("%04x", (int) ch));
      } else {
        output.append(ch);
      }
    }

    return output.toString();
  }
}
