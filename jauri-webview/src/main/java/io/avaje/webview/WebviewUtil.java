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
