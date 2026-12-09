package io.avaje.webview;

/**
 * A system material that the window draws behind the page, like Mica on Windows 11 or vibrancy on
 * macOS.
 *
 * <p>A backdrop only shows where the page is see-through, so give {@code html} and {@code body} a
 * transparent {@code background} in CSS. Setting a backdrop makes the web view itself transparent
 * on its own, {@link Webview.Builder#transparent(boolean)} is not needed for it. While a material
 * is shown the page also gets a {@code data-backdrop} attribute on {@code <html>}, see {@link
 * Webview.Builder#backdrop(Backdrop, Backdrop...)}.
 *
 * <p>The materials belong to a platform. Name one for each platform in a list and the first the
 * system supports wins: {@code backdrop(MICA, WINDOW_BACKGROUND)} gives Mica on Windows 11 and
 * window vibrancy on macOS. Where nothing in the list is available the window stays as it is and
 * nothing fails, see {@link Webview#isBackdropSupported(Backdrop)}.
 *
 * <table>
 *   <caption>Platform support</caption>
 *   <tr><th>Value</th><th>Windows 11 22H2+</th><th>Windows 11 21H2</th><th>Windows 10</th><th>macOS</th><th>Linux</th></tr>
 *   <tr><td>{@link #MICA}</td><td>yes</td><td>yes</td><td>no</td><td>no</td><td>no</td></tr>
 *   <tr><td>{@link #MICA_ALT}, {@link #ACRYLIC}</td><td>yes</td><td>no</td><td>no</td><td>no</td><td>no</td></tr>
 *   <tr><td>{@link #SIDEBAR}, {@link #WINDOW_BACKGROUND}, {@link #UNDER_WINDOW}, {@link #HUD}, {@link #POPOVER}</td><td>no</td><td>no</td><td>no</td><td>yes</td><td>no</td></tr>
 *   <tr><td>{@link #AUTO}, {@link #NONE}</td><td colspan="5">everywhere, they pick the best material or none</td></tr>
 * </table>
 *
 * @see Webview.Builder#backdrop(Backdrop, Backdrop...)
 * @see Webview#setBackdrop(Backdrop, Backdrop...)
 */
public enum Backdrop {

  /** No material, the window is drawn as usual. This is the default. */
  NONE,

  /**
   * The best material of the platform, and no material where it has none. That is {@link #MICA} on
   * Windows 11 and {@link #WINDOW_BACKGROUND} on macOS. The set grows with the library, so an app
   * that wants a native look everywhere and simply works picks this.
   */
  AUTO,

  /**
   * <b>Windows 11.</b> Mica, the subtle material that takes a tint from the desktop wallpaper. It
   * is the material for the main window of an app.
   */
  MICA,

  /**
   * <b>Windows 11 22H2+.</b> Mica Alt, a stronger variant of {@link #MICA} with more of the
   * wallpaper tint. Windows uses it behind tabbed title bars.
   */
  MICA_ALT,

  /**
   * <b>Windows 11 22H2+.</b> Acrylic, a blurred, frosted material. It is meant for short-lived
   * surfaces like flyouts and menus rather than for a main window.
   */
  ACRYLIC,

  /**
   * <b>macOS.</b> The material of a source list or sidebar, as in Finder and Mail
   * ({@code NSVisualEffectView.Material.sidebar}).
   */
  SIDEBAR,

  /**
   * <b>macOS.</b> The material of an ordinary window background, the macOS counterpart of {@link
   * #MICA} ({@code .windowBackground}).
   */
  WINDOW_BACKGROUND,

  /**
   * <b>macOS.</b> A stronger blur of what is behind the window, meant for the surface under other
   * content ({@code .underWindowBackground}).
   */
  UNDER_WINDOW,

  /**
   * <b>macOS.</b> The dark, translucent material of heads-up displays and overlays ({@code
   * .hudWindow}).
   */
  HUD,

  /** <b>macOS.</b> The material of popovers ({@code .popover}). */
  POPOVER;

  /**
   * Returns the name that the page sees in its {@code data-backdrop} attribute: the constant in
   * lower case with hyphens, for example {@code mica-alt}.
   *
   * @return the attribute value, for example {@code "under-window"}
   */
  String attributeValue() {
    return name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
  }
}
