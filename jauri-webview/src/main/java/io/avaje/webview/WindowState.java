package io.avaje.webview;

/**
 * The state of a window, see {@link Webview#getWindowState()} and {@link
 * Webview#onWindowState(java.util.function.Consumer)}.
 */
public enum WindowState {
  /** Neither maximized, minimized nor full screen. */
  NORMAL,
  /** Maximized, filling the work area of the screen. */
  MAXIMIZED,
  /** Minimized to the task bar or the dock. */
  MINIMIZED,
  /** Full screen. */
  FULLSCREEN
}
