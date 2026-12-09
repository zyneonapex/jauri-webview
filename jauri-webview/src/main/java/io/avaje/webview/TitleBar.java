package io.avaje.webview;

import org.jspecify.annotations.Nullable;

/**
 * The colors of the native title bar and the window border, as {@code 0xRRGGBB}. A color that is
 * {@code null} stays the one of the system.
 *
 * <p>This is a Windows 11 feature (build 22000 and later); see {@link
 * Webview#isTitleBarStyleSupported()}. Elsewhere it does nothing, and the window keeps the title
 * bar of the system. A borderless window has no title bar to color.
 *
 * <p>Together with a {@linkplain Backdrop backdrop} and {@link Webview#setDarkAppearance(boolean)}
 * it lets a window with a native title bar look as if the app had drawn it:
 *
 * <pre>{@code
 * webview.setTitleBar(TitleBar.of(0x1E1E2E, 0xCDD6F4));
 * }</pre>
 *
 * @param caption the background of the title bar, or {@code null}
 * @param text the color of the title and of the buttons, or {@code null}
 * @param border the color of the border around the window, or {@code null}
 */
public record TitleBar(@Nullable Integer caption, @Nullable Integer text, @Nullable Integer border) {

  /** The colors of the system. */
  public static final TitleBar SYSTEM = new TitleBar(null, null, null);

  /**
   * A title bar with a background and a text color.
   *
   * @param caption the background as {@code 0xRRGGBB}
   * @param text the text color as {@code 0xRRGGBB}
   * @return the colors
   */
  public static TitleBar of(int caption, int text) {
    return new TitleBar(caption & 0xFFFFFF, text & 0xFFFFFF, null);
  }

  /**
   * A copy with another border color.
   *
   * @param border the border color as {@code 0xRRGGBB}
   * @return the colors
   */
  public TitleBar withBorder(int border) {
    return new TitleBar(caption, text, border & 0xFFFFFF);
  }
}
