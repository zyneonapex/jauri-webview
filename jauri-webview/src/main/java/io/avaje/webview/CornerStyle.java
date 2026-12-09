package io.avaje.webview;

/**
 * How the corners of the window are drawn.
 *
 * <p>This is a Windows 11 feature (build 22000 and later); see {@link
 * Webview#isTitleBarStyleSupported()}. Elsewhere it does nothing.
 */
public enum CornerStyle {
  /** What the system decides. */
  DEFAULT,
  /** Sharp corners. */
  SQUARE,
  /** Round corners. */
  ROUND,
  /** Slightly round corners. */
  ROUND_SMALL
}
