package io.avaje.webview;

/**
 * Which elements of a page start a window drag when they are marked as a drag region of a
 * borderless window, with {@code data-jauri-drag-region}, {@code data-webview-drag} or {@code
 * data-tauri-drag-region}. Set it with {@link Webview.Builder#dragRegionMode(DragRegionMode)}.
 *
 * <p>The CSS property {@code -webkit-app-region: drag} always applies to the children of the
 * element too, as it does in Electron. {@code no-drag} and {@code data-webview-no-drag} cut a hole
 * into a region in every mode.
 */
public enum DragRegionMode {
  /**
   * Only the marked element itself drags, the way Tauri does it. Its children, such as buttons and
   * the text of a {@code <span>}, do not, and clicks on them arrive as usual.
   */
  STRICT,
  /**
   * The marked element and everything inside it drags. Every button of a title bar needs {@code
   * data-webview-no-drag} to stay clickable.
   */
  INHERIT,
  /**
   * Like {@link #INHERIT}, except that controls never drag: {@code button}, {@code a[href]},
   * {@code input}, {@code select}, {@code textarea}, {@code label}, {@code summary} and elements
   * with {@code role="button"} or editable content. This is the default.
   */
  INHERIT_EXCEPT_CONTROLS
}
