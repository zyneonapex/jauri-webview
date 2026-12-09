package io.avaje.webview;

import java.util.Locale;

/**
 * The operating system family the app runs on. It replaces {@code os.name} parsing in apps, for
 * example to choose a system material:
 *
 * <pre>{@code
 * var material = Webview.platform() == Platform.WINDOWS ? Backdrop.MICA : Backdrop.NONE;
 * }</pre>
 *
 * <p>For "does this system draw that material" ask {@link Webview#isBackdropSupported(Backdrop)}
 * instead, since the platform alone does not tell: Windows 10 and Windows 11 differ.
 *
 * @see Webview#platform()
 */
public enum Platform {

  /** Microsoft Windows, rendered with WebView2. */
  WINDOWS,

  /** Apple macOS, rendered with WKWebView. */
  MACOS,

  /** Linux, rendered with WebKitGTK. */
  LINUX,

  /** Any other system. The library does not run there. */
  OTHER;

  private static final Platform CURRENT = detect();

  /**
   * Returns the platform of this JVM.
   *
   * @return the platform, never {@code null}
   */
  static Platform current() {
    return CURRENT;
  }

  private static Platform detect() {
    final var os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    if (os.contains("win")) {
      return WINDOWS;
    }
    if (os.contains("mac")) {
      return MACOS;
    }
    if (os.contains("linux")) {
      return LINUX;
    }
    return OTHER;
  }
}
