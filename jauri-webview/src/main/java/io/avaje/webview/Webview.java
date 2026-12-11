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

/**
 * A native webview window.
 *
 * <p>Renders HTML or a URL, runs JavaScript in the page, and binds Java callbacks into the page's
 * JavaScript environment.
 */
public interface Webview extends Closeable, Runnable {

  /**
   * Creates a new builder to configure and instantiate a {@code Webview}.
   *
   * @return a new Builder instance
   */
  static Builder builder() {
    return new WebviewBuilder();
  }

  /**
   * Tells whether {@link Builder#assets(String, WebviewAssetHandler)} works on this platform.
   * Without it, serve the pages another way, for example from a local HTTP server.
   *
   * @return {@code true} if app schemes are supported
   */
  static boolean assetsSupported() {
    return WebviewUtil.assetsSupported();
  }

  /**
   * Tells whether this system draws {@code backdrop}. {@link Backdrop#NONE} is always supported,
   * and {@link Backdrop#AUTO} is too, since it falls back to no material.
   *
   * <p>Apps can use it to pick a look of their own where there is no material:
   *
   * <pre>{@code
   * var material = Webview.isBackdropSupported(Backdrop.MICA);
   * Webview.builder().backdrop(Backdrop.AUTO).html(material ? transparentPage : solidPage);
   * }</pre>
   *
   * <p>Pages can also tell for themselves, see the {@code data-backdrop} attribute of {@link
   * Builder#backdrop(Backdrop, Backdrop...)}.
   *
   * @param backdrop the material to ask about
   * @return {@code true} if the window shows it, {@code false} if it would be ignored
   */
  static boolean isBackdropSupported(@NonNull Backdrop backdrop) {
    return WebviewUtil.backdropSupported(backdrop);
  }

  /**
   * Tells whether {@link Builder#onPermission(PermissionHandler)} and {@link
   * Builder#onDownload(DownloadHandler)} are heard on this system. That is the case on Windows and
   * Linux; on macOS the web view decides.
   *
   * @return {@code true} if permissions and downloads can be decided by the app
   */
  static boolean isPermissionAndDownloadControlSupported() {
    return Platform.current() != Platform.MACOS;
  }

  /**
   * Tells whether the window can be asked for and moved to a position ({@link #getPosition()},
   * {@link #setPosition(int, int)}, {@link #center()}, {@link #onMoved(java.util.function.Consumer)})
   * and put on top of other windows ({@link #setAlwaysOnTop(boolean)}). That is the case on Windows
   * and macOS; a Wayland compositor does not let apps do any of it.
   *
   * @return {@code true} if the window can be placed
   */
  static boolean isWindowPlacementSupported() {
    return Platform.current() == Platform.WINDOWS || Platform.current() == Platform.MACOS;
  }

  /**
   * Tells whether {@link #onFileDrop(java.util.function.Consumer)} can tell paths of dropped files
   * on this system. That is the case on Windows; elsewhere the page still gets its own {@code
   * drop} events, but without paths.
   *
   * @return {@code true} if dropped files arrive with their paths
   */
  static boolean isFileDropSupported() {
    return Platform.current() == Platform.WINDOWS;
  }

  /**
   * Tells whether {@link #setTitleBar(TitleBar)} and {@link #setCornerStyle(CornerStyle)} change
   * anything on this system. That is the case on Windows 11, build 22000 and later.
   *
   * @return {@code true} if the colors and corners of the window can be set
   */
  static boolean isTitleBarStyleSupported() {
    return Platform.current() == Platform.WINDOWS
        && io.avaje.webview.windows.Win32WebView.titleBarStyleSupported();
  }

  /**
   * Returns the operating system family of this JVM, so apps do not have to parse {@code os.name}.
   * To ask what the system can do, such as drawing a material, use the matching query like {@link
   * #isBackdropSupported(Backdrop)} instead, because versions of one platform differ.
   *
   * @return the platform, never {@code null}
   */
  static Platform platform() {
    return Platform.current();
  }

  /**
   * Returns the origin under which the pages of an app scheme load on this platform: {@code
   * <scheme>://localhost} on Linux and macOS, {@code https://<scheme>.localhost} on Windows, where
   * WebView2 serves the scheme through an intercepted virtual host.
   *
   * @param scheme the scheme passed to {@link Builder#assets(String, WebviewAssetHandler)}
   * @return the origin without trailing slash, for example {@code app://localhost}
   */
  static String assetOrigin(String scheme) {
    return WebviewUtil.assetOrigin(WebviewUtil.checkScheme(scheme));
  }

  /**
   * Opens {@code uri} in the user's default browser, or in their mail client for a {@code mailto:}
   * link.
   *
   * @param uri an {@code http}, {@code https} or {@code mailto} URI
   * @throws IllegalArgumentException for any other kind of URI
   * @throws UncheckedIOException if the operating system couldn't be asked to open it
   */
  static void openExternal(@NonNull URI uri) {
    WebviewUtil.openExternal(uri);
  }

  /**
   * Returns the native window handle/pointer.
   *
   * <p>Direct access to native memory. Only worth reaching for when integrating with another
   * native library, and only with the platform's threading rules in mind.
   *
   * @return the {@link MemorySegment} pointing to the native window
   */
  MemorySegment nativeWindowPointer();

  /**
   * Sets the HTML content of the webview directly.
   *
   * @param html the HTML string to render, or {@code null} to clear
   */
  void setHTML(@Nullable String html);

  /**
   * Navigates the webview to the specified URL.
   *
   * @param url the URL to load, such as "https://google.com", or {@code null}
   */
  void navigate(@Nullable String url);

  /**
   * Loads the current page again, the way the reload button of a browser does. It also brings a
   * page back after {@link #onCrashed(java.util.function.Consumer)} or {@link
   * #onLoadFailed(java.util.function.Consumer)}, because the web view remembers the address that
   * failed. Like {@link #navigate(String)} it is not checked by {@link #onNavigate(Predicate)}.
   */
  void reload();

  /**
   * Returns the URL of the current page.
   *
   * @implNote Content from {@link #setHTML(String)} appears as {@code "about:blank"} for it.
   * @return the URL, or an empty string if nothing has loaded yet
   */
  String getPageUrl();

  /**
   * Sets the {@code User-Agent} that the page's requests send. Applies from the next page load.
   *
   * @param userAgent the full user agent string
   * @see Builder#userAgent(String)
   */
  void setUserAgent(@NonNull String userAgent);

  /**
   * Sets the title of the native window.
   *
   * @param title the window title
   */
  void setTitle(@NonNull String title);

  /**
   * Hides the window's contents from screen capture, so screenshots, recordings, and screen shares see a blank area instead.
   *
   * @implNote Does nothing on linux.
   * @param enabled {@code true} to hide the window from capture, {@code false} to allow it again
   * @see Builder#contentProtection(boolean)
   */
  void setContentProtection(boolean enabled);

  /**
   * Sets the minimum window dimensions.
   *
   * @param width the minimum width in pixels
   * @param height the minimum height in pixels
   */
  void setMinSize(int width, int height);

  /**
   * Sets the maximum window dimensions.
   *
   * @param width the maximum width in pixels
   * @param height the maximum height in pixels
   */
  void setMaxSize(int width, int height);

  /**
   * Resizes the window to the specified dimensions.
   *
   * @param width the width in pixels
   * @param height the height in pixels
   */
  void setSize(int width, int height);

  /**
   * Sets the window size and prevents the user from manually resizing it.
   *
   * @param width the width in pixels
   * @param height the height in pixels
   */
  void setFixedSize(int width, int height);

  /**
   * Registers a script to run automatically on every page load. Iframes are excluded by default.
   *
   * @param script the JavaScript source code to run
   * @implNote The script is executed immediately after the {@code window.load} event.
   * @see #setInitScript(String, boolean)
   */
  void setInitScript(@NonNull String script);

  /**
   * Registers a script to run automatically on every page load.
   *
   * @param script the JavaScript source code to run
   * @param allowNestedAccess {@code true} to inject the script into nested iframes as well
   * @implNote The script is executed immediately after the {@code window.load} event.
   */
  void setInitScript(@NonNull String script, boolean allowNestedAccess);

  /**
   * Evaluates the provided JavaScript string immediately in the current context.
   *
   * <p>Nothing comes back from the script. Use {@link #evalResult} when you need a value.
   *
   * @param script the JavaScript source code to execute
   */
  void eval(@NonNull String script);

  /**
   * Evaluates a JavaScript expression in the current page and returns its value.
   *
   * <p>You can use {@code await} in the expression, and if it returns a {@code Promise} the future
   * waits for it. The value comes back as JSON from {@code JSON.stringify}, and {@code undefined}
   * comes back as {@code "null"}.
   *
   * {@snippet :
   * webview.evalResult("document.title")
   *     .thenAccept(title -> System.out.println(title)); // "My App" with its JSON quotes
   * webview.evalResult("await fetch('/status').then(r => r.json())")
   *     .thenAccept(json -> System.out.println(json));
   * }
   *
   * <p>The future completes on the UI thread, so {@code get()} and {@code join()} will throw {@link
   * IllegalStateException} if called on the UI thread.
   *
   * @param expression a single JavaScript expression, such as {@code "document.title"}. To run
   *     several statements, wrap them in an IIFE.
   * @return a future holding the result as JSON
   */
  CompletableFuture<String> evalResult(@NonNull String expression);

  /**
   * Binds a Java callback to a global JavaScript function.
   *
   * <p>Calling the function from JavaScript returns a {@code Promise} that settles once the Java
   * handler finishes, so the browser UI thread keeps running while Java works.
   *
   * @param name the name of the function on the JavaScript {@code window} object, such as
   *     "submitData"
   * @param handler the callback logic to execute when the function is invoked
   * @implNote Binds persist across page navigations. Callbacks are registered after {@code
   *     window.load}.
   */
  void bind(@NonNull String name, @NonNull WebviewBinding handler);

  /**
   * Binds an asynchronous Java callback to a global JavaScript function.
   *
   * <p>Unlike {@link #bind(String, WebviewBinding)} the handler doesn't have to produce the
   * result on the UI thread: it returns a {@link java.util.concurrent.CompletionStage}, and the
   * {@code Promise} in the page settles when that stage completes, from any thread. Long-running
   * work therefore never blocks the window.
   *
   * <pre>{@code
   * webview.bindAsync("loadData", args ->
   *     CompletableFuture.supplyAsync(() -> repository.loadJson(args), executor));
   * }</pre>
   *
   * @param name the name of the function on the JavaScript {@code window} object
   * @param handler the callback, started on the UI thread
   */
  void bindAsync(@NonNull String name, @NonNull AsyncWebviewBinding handler);

  /**
   * Removes a previously bound JavaScript function.
   *
   * @param name the name of the function to unbind
   */
  void unbind(@NonNull String name);

  /**
   * Schedules a task to be executed on the webview's internal event thread.
   *
   * <p>The safe way to touch webview state from a background thread.
   *
   * @param handler the task to run on the event thread
   */
  void dispatch(@NonNull Runnable handler);

  /**
   * Opens the developer tools (Web Inspector) of this webview in their own window. Only works if
   * the webview was built with {@link Builder#enableDeveloperTools(boolean)}, otherwise nothing
   * happens. On macOS it uses WebKit's inspector of {@code WKWebView} and does nothing where that
   * isn't available.
   */
  void openDevTools();

  /**
   * Starts the webview event loop.
   *
   * <p>Blocks until the window closes or {@link #close()} is called, unless the webview is
   * configured in asynchronous mode.
   *
   * @see #close()
   */
  @Override
  void run();

  /**
   * Closes the webview window and releases all associated native resources. This will cause the
   * {@link #run()} loop to exit.
   */
  @Override
  void close();

  /**
   * Requests the window to use a dark theme appearance.
   *
   * @param shouldAppearDark {@code true} for dark mode, {@code false} for light mode
   */
  void setDarkAppearance(boolean shouldAppearDark);

  /**
   * Colors the native title bar and the border of the window. On systems that cannot do it, see
   * {@link #isTitleBarStyleSupported()}, nothing changes.
   *
   * @param titleBar the colors, {@link TitleBar#SYSTEM} to go back to those of the system
   */
  void setTitleBar(@NonNull TitleBar titleBar);

  /**
   * Sets how the corners of the window are drawn. On systems that cannot do it, see {@link
   * #isTitleBarStyleSupported()}, nothing changes.
   *
   * @param cornerStyle the corners, {@link CornerStyle#DEFAULT} to go back to those of the system
   */
  void setCornerStyle(@NonNull CornerStyle cornerStyle);

  /**
   * Sets the color behind the page: what shows before the first page has painted, while it loads,
   * and wherever the page itself has no background. Without a call the web view keeps the color
   * of the system, white on Windows and Linux.
   *
   * <p>It has no effect while the window is {@linkplain Builder#transparent(boolean) transparent}
   * or shows a {@linkplain Builder#backdrop(Backdrop, Backdrop...) backdrop}; the color is kept
   * and comes back when a backdrop is switched to {@link Backdrop#NONE}. A page that paints its
   * own background covers it.
   *
   * @param rgb the color as {@code 0xRRGGBB}, any alpha bits are ignored
   */
  void setBackgroundColor(int rgb);

  /**
   * Shows the buttons of the system, minimize, maximize and close, over a borderless window, the
   * way Electron's {@code titleBarOverlay} does. See {@link Builder#titleBarOverlay(boolean)}.
   *
   * @param overlay {@code true} to show them, {@code false} to hide them
   */
  void setTitleBarOverlay(boolean overlay);

  /**
   * Changes the system material behind the page, for example from {@link Backdrop#MICA} to {@link
   * Backdrop#ACRYLIC}, or removes it with {@link Backdrop#NONE}. The call is queued like the other
   * window calls and works from any thread.
   *
   * <p>Name the materials of several platforms to get a native look on each: the first the system
   * supports wins, {@code setBackdrop(MICA, WINDOW_BACKGROUND)} gives Mica on Windows 11, window
   * vibrancy on macOS and no material elsewhere.
   *
   * <p>A backdrop makes the web view transparent. The page has to leave its own background
   * transparent, or it covers the material. {@link Backdrop#NONE} takes the transparency back
   * unless the window was built with {@link Builder#transparent(boolean)}. The {@code
   * data-backdrop} attribute of the page follows the change.
   *
   * <p>If you ask for one single material that the system does not have, the call is ignored with
   * a warning in the log, see {@link #isBackdropSupported(Backdrop)}. A list, {@link
   * Backdrop#AUTO} and {@link Backdrop#NONE} never warn.
   *
   * @param first the material to show, or the first choice
   * @param fallbacks the choices after it, tried in order
   */
  void setBackdrop(@NonNull Backdrop first, @NonNull Backdrop... fallbacks);

  /**
   * Maximizes the webview window to fill the screen.
   *
   * @return this Webview instance for chaining
   */
  Webview maximizeWindow();

  /**
   * Restores a maximized webview window back to its prior size and position.
   *
   * @return this Webview instance for chaining
   */
  Webview unmaximizeWindow();

  /**
   * Reports whether the webview window is currently maximized.
   *
   * @return {@code true} if the window is maximized
   */
  boolean isMaximized();

  /**
   * Switches the webview window to fullscreen mode.
   *
   * @return this Webview instance for chaining
   */
  Webview fullscreen();

  /**
   * Minimizes the webview window to the taskbar/dock.
   *
   * @return this Webview instance for chaining
   */
  Webview minimizeWindow();

  /**
   * Restores a minimized webview window back to its prior size and position.
   *
   * @return this Webview instance for chaining
   */
  Webview unminimizeWindow();

  /**
   * Reports whether the webview window is currently hidden.
   *
   * @return {@code true} if the window is hidden
   */
  boolean isHidden();

  /**
   * Begins a native window-move operation, as if the user had grabbed the title bar and started
   * dragging.
   *
   * <p>Call this from a binding invoked on {@code mousedown} over a custom draggable area (e.g. a
   * custom title bar) to make that area drag the window.
   *
   * {@snippet :
   * webview.bind("startDrag", req -> {
   *   webview.startWindowDrag();
   *   return null;
   * });
   * }
   */
  void startWindowDrag();

  /**
   * Sets the icon for the webview window.
   *
   * @param path path to the icon file
   */
  void setIcon(Path path);

  /**
   * Sets the icon for the webview window, for icons held as classpath resources.
   *
   * @param uri location of the icon file
   */
  void setIcon(URI uri);

  /**
   * Hides the window without closing it. The page keeps running, and {@link #showWindow()} brings
   * the window back.
   *
   * @return this Webview instance for chaining
   */
  Webview hideWindow();

  /**
   * Shows the window if the window is hidden.
   *
   * @return this Webview instance for chaining
   * @see Builder#showOnFirstLoad(boolean)
   */
  Webview showWindow();

  /**
   * Restores the window after it was minimized.
   *
   * @return this Webview instance for chaining
   */
  Webview restoreWindow();

  /**
   * Returns whether the window is minimized.
   *
   * @return {@code true} if the window is minimized
   * @implNote On Linux this may always return {@code false}, because many Wayland compositors
   *     don't tell applications when they are minimized.
   */
  boolean isMinimized();

  /**
   * Leaves fullscreen and puts the window back how it was before.
   *
   * @return this Webview instance for chaining
   */
  Webview exitFullscreen();

  /**
   * Returns whether the window is fullscreen.
   *
   * @return {@code true} if the window is fullscreen
   */
  boolean isFullscreen();

  /**
   * Brings the window to the front and gives it keyboard focus, restoring it first if minimized.
   *
   * @return this Webview instance for chaining
   * @implNote Operating systems don't let applications steal focus freely. If another
   *     application is in use, the window may just flash in the taskbar or bounce in the dock.
   */
  Webview focusWindow();

  /**
   * Returns the size of the window's content area, the same size {@link #setSize(int, int)}
   * sets.
   *
   * @return the content size
   */
  WindowSize getSize();

  /**
   * Adds a check that runs when the user tries to close the window. Return {@code false} to keep
   * the window open, for example to ask the user whether they really want to close.
   *
   * <p>Calling {@link #close()} never runs this check.
   *
   * @param allowClose returns {@code true} to let the window close
   */
  void onCloseRequested(@NonNull BooleanSupplier allowClose);

  /**
   * Adds a listener that's called when the content size changes, whether the user resized the
   * window, it was maximized, or you called {@link #setSize(int, int)}.
   *
   * @param listener receives the new content size
   */
  void onResize(@NonNull Consumer<WindowSize> listener);

  /**
   * Tells the state of the window right now.
   *
   * <p>Full screen wins over minimized, and minimized over maximized: a maximized window that is
   * minimized is {@link WindowState#MINIMIZED}. {@link #isMaximized()} still says {@code true} for
   * it on most systems.
   *
   * @return the state
   */
  WindowState getWindowState();

  /**
   * Adds a listener that's called every time the window changes between {@link
   * WindowState#NORMAL}, {@link WindowState#MAXIMIZED}, {@link WindowState#MINIMIZED} and {@link
   * WindowState#FULLSCREEN}, whoever caused it: the user, a snap gesture, a keyboard shortcut or
   * a call of this library. Equal states are not reported twice.
   *
   * <p>A window that borderless pages control also tells its page, see {@code
   * window.jauri.window.onStateChange} in the README.
   *
   * @param listener receives the new state, on the UI thread
   */
  void onWindowState(@NonNull Consumer<WindowState> listener);

  /**
   * Adds a listener that's called when the window becomes maximized, for example to switch the
   * icon of a title bar button. Minimizing a maximized window and restoring it do not call it.
   *
   * @param listener runs on the UI thread
   */
  void onMaximized(@NonNull Runnable listener);

  /**
   * Adds a listener that's called when the window stops being maximized, because the user
   * dragged it away, double clicked the title bar or you called {@link #unmaximizeWindow()}.
   * Minimizing a maximized window does not call it.
   *
   * @param listener runs on the UI thread
   */
  void onUnmaximized(@NonNull Runnable listener);

  /**
   * Adds a listener that's called when the window gains or loses keyboard focus.
   *
   * @param listener receives {@code true} on focus and {@code false} on blur
   */
  void onFocusChanged(@NonNull Consumer<Boolean> listener);

  /**
   * Zooms the page, like Ctrl and the plus key do in a browser. The zoom stays when the page
   * changes.
   *
   * @param factor {@code 1.0} is normal, {@code 1.5} is 150 percent
   * @throws IllegalArgumentException if {@code factor} is not above zero
   */
  void setZoom(double factor);

  /**
   * Tells the zoom that {@link #setZoom(double)} set last, {@code 1.0} at first. A zoom that the
   * user chose with the keyboard or the mouse wheel is not included.
   *
   * @return the zoom factor
   */
  double getZoom();

  /**
   * Allows or blocks the context menu that opens on a right click of the page. The page still
   * gets its {@code contextmenu} event, so a page that shows a menu of its own keeps working: only
   * a menu that nobody handled is stopped.
   *
   * @param enabled {@code false} to stop the menu of the web view ("Reload", "Inspect" and so on)
   */
  void setContextMenuEnabled(boolean enabled);

  /**
   * Allows or blocks the shortcuts a browser brings along: reload ({@code F5}, {@code Ctrl+R}),
   * find, print, zoom ({@code Ctrl} with {@code +}, {@code -}, {@code 0} or the mouse wheel), the
   * inspector keys ({@code F12}, {@code Ctrl+Shift+I}) and the like. The page still receives the
   * key events, so its own shortcuts keep working. On Windows the shortcuts and the zoom control of
   * WebView2 are switched off natively too. Open the inspector with {@link #openDevTools()}
   * instead. Defaults to {@code true}.
   *
   * @param enabled {@code false} to make the page behave like an app and not like a browser
   */
  void setBrowserShortcutsEnabled(boolean enabled);

  /**
   * Deletes what the current page stored in this web view: local and session storage, cookies that
   * scripts can see, the cache storage, IndexedDB databases and service workers. This works from
   * the page, so it covers the origin that is showing, not other sites, and not cookies that
   * the server marked {@code HttpOnly}.
   */
  void clearSiteData();

  /**
   * Looks for text in the page and selects the next match, the way the search of a browser does.
   * Call it again with the same text to go on to the next match.
   *
   * @param text what to look for
   * @param caseSensitive {@code true} to tell upper from lower case
   * @param backwards {@code true} to look towards the start of the page
   */
  void findInPage(@NonNull String text, boolean caseSensitive, boolean backwards);

  /** Removes the selection that {@link #findInPage(String, boolean, boolean)} made. */
  void clearFind();

  /**
   * Opens the print dialog of the page, like {@code window.print()}. Where the system web view
   * does not show one, nothing happens.
   */
  void print();

  /**
   * Tells where the window is, see {@link #isWindowPlacementSupported()}.
   *
   * @return the position, or {@code null} where the system does not tell
   */
  @Nullable
  WindowPosition getPosition();

  /**
   * Moves the window. Does nothing where {@link #isWindowPlacementSupported()} is {@code false}.
   *
   * @param x the left edge of the window in pixels
   * @param y the top edge of the window in pixels
   */
  void setPosition(int x, int y);

  /** Puts the window in the middle of the screen. Does nothing where it cannot be placed. */
  void center();

  /**
   * Adds a listener that's called when the window has moved, whether the user dragged it or you
   * called {@link #setPosition(int, int)}. Equal positions are not reported twice.
   *
   * @param listener receives the new position, on the UI thread
   */
  void onMoved(@NonNull Consumer<WindowPosition> listener);

  /**
   * Keeps the window above all others, or stops doing so. Does nothing where {@link
   * #isWindowPlacementSupported()} is {@code false}.
   *
   * @param alwaysOnTop {@code true} to stay on top
   */
  void setAlwaysOnTop(boolean alwaysOnTop);

  /**
   * Lets the user resize the window, or not. A window that cannot be resized can still be resized
   * by {@link #setSize(int, int)}. Unlike {@link #setFixedSize(int, int)} it keeps the size.
   *
   * @param resizable {@code false} to take away the frame to drag and the maximize button
   */
  void setResizable(boolean resizable);

  /**
   * Adds a listener that gets the paths of files that the user drops on the page. Nothing is
   * loaded or opened by this library: it only tells you, so dropping an {@code .html} file on the
   * page never navigates away unless you do it.
   *
   * <p>The page's own {@code drop} events keep working, so an app can mix this with its own drag
   * and drop in the page, for example for elements that are dragged around inside it. A page that
   * handles a drop itself, with {@code preventDefault()}, gets the file just the same; the page
   * decides what it wants from it and this listener decides what the app wants.
   *
   * <p>Registering a listener is what turns the feature on, so a window without one costs
   * nothing. See {@link #isFileDropSupported()} for where the paths arrive.
   *
   * @param listener receives the dropped paths, on the UI thread
   */
  void onFileDrop(@NonNull Consumer<FileDrop> listener);

  /**
   * Adds a listener that's called when a page could not be loaded, for example because the server
   * is unreachable, the name does not resolve or the certificate is wrong. A navigation that was
   * cancelled, because you vetoed it in {@link #onNavigate(Predicate)} or the page was replaced
   * by another one, is not a failure.
   *
   * <p>The system shows its own error page where it has one; this only tells you, so an app can
   * show something better with {@link #navigate(String)} or {@link #setHTML(String)}.
   *
   * @param listener receives what failed, on the UI thread
   */
  void onLoadFailed(@NonNull Consumer<LoadFailure> listener);

  /**
   * Adds a listener that's called when the process that renders the page crashed or was killed,
   * for example because the system ran out of memory. The window stays open but shows nothing
   * useful; call {@link #navigate(String)} again to bring the page back.
   *
   * @param listener receives a short reason such as {@code "render process exited"}, on the UI
   *     thread
   */
  void onCrashed(@NonNull Consumer<String> listener);

  /**
   * Adds a listener that's called with the theme of the operating system, as soon as the page has
   * told it and every time the user switches between light and dark.
   *
   * <p>The page reports it, so the first call comes with the first page load. It works the same on
   * every platform. The page can use it, too: {@code <html>} carries {@code data-system-theme}
   * with the value {@code light} or {@code dark}.
   *
   * @param listener receives {@code true} for a dark system theme and {@code false} for a light
   *     one
   * @see Builder#followSystemTheme(boolean)
   */
  void onThemeChanged(@NonNull Consumer<Boolean> listener);

  /**
   * Shows the file dialog of the system to pick one file to open. The window stays blocked for as
   * long as the dialog is open on Windows and macOS, on Linux it works as a modal window.
   *
   * @param title the title of the dialog, or {@code null} for the one of the system
   * @param filters the file types to offer, none for all files
   * @return the file, or empty if the user cancelled; it completes on the UI thread
   */
  CompletableFuture<Optional<Path>> openFile(@Nullable String title, @NonNull FileFilter... filters);

  /**
   * Like {@link #openFile(String, FileFilter...)}, and the dialog starts in a folder.
   *
   * @param title the title of the dialog, or {@code null} for the one of the system
   * @param directory the folder the dialog starts in, or {@code null} for the one of the system; a
   *     folder that does not exist is ignored
   * @param filters the file types to offer, none for all files
   * @return the file, or empty if the user cancelled; it completes on the UI thread
   */
  CompletableFuture<Optional<Path>> openFile(
      @Nullable String title, @Nullable Path directory, @NonNull FileFilter... filters);

  /**
   * Shows the file dialog of the system to pick several files to open.
   *
   * @param title the title of the dialog, or {@code null} for the one of the system
   * @param filters the file types to offer, none for all files
   * @return the files, empty if the user cancelled; it completes on the UI thread
   */
  CompletableFuture<List<Path>> openFiles(@Nullable String title, @NonNull FileFilter... filters);

  /**
   * Like {@link #openFiles(String, FileFilter...)}, and the dialog starts in a folder.
   *
   * @param title the title of the dialog, or {@code null} for the one of the system
   * @param directory the folder the dialog starts in, or {@code null} for the one of the system
   * @param filters the file types to offer, none for all files
   * @return the files, empty if the user cancelled; it completes on the UI thread
   */
  CompletableFuture<List<Path>> openFiles(
      @Nullable String title, @Nullable Path directory, @NonNull FileFilter... filters);

  /**
   * Shows the file dialog of the system to pick where a file is saved. The user is asked before an
   * existing file is replaced; nothing is written.
   *
   * @param title the title of the dialog, or {@code null} for the one of the system
   * @param suggestedName the file name to start with, or {@code null}
   * @param filters the file types to offer, none for all files; the first one adds its ending if
   *     the user types none
   * @return the path, or empty if the user cancelled; it completes on the UI thread
   */
  CompletableFuture<Optional<Path>> saveFile(
      @Nullable String title, @Nullable String suggestedName, @NonNull FileFilter... filters);

  /**
   * Like {@link #saveFile(String, String, FileFilter...)}, and the dialog starts in a folder.
   *
   * @param title the title of the dialog, or {@code null} for the one of the system
   * @param directory the folder the dialog starts in, or {@code null} for the one of the system
   * @param suggestedName the file name to start with, or {@code null}
   * @param filters the file types to offer, none for all files
   * @return the path, or empty if the user cancelled; it completes on the UI thread
   */
  CompletableFuture<Optional<Path>> saveFile(
      @Nullable String title,
      @Nullable Path directory,
      @Nullable String suggestedName,
      @NonNull FileFilter... filters);

  /**
   * Shows the file dialog of the system to pick a folder.
   *
   * @param title the title of the dialog, or {@code null} for the one of the system
   * @return the folder, or empty if the user cancelled; it completes on the UI thread
   */
  CompletableFuture<Optional<Path>> pickFolder(@Nullable String title);

  /**
   * Like {@link #pickFolder(String)}, and the dialog starts in a folder.
   *
   * @param title the title of the dialog, or {@code null} for the one of the system
   * @param directory the folder the dialog starts in, or {@code null} for the one of the system
   * @return the folder, or empty if the user cancelled; it completes on the UI thread
   */
  CompletableFuture<Optional<Path>> pickFolder(@Nullable String title, @Nullable Path directory);

  /**
   * Adds a listener that's called every time a page finishes loading, whether from {@link
   * #navigate(String)}, {@link #setHTML(String)}, or the user following a link.
   *
   * @param listener receives the URL of the loaded page
   */
  void onPageLoaded(@NonNull Consumer<String> listener);

  /**
   * Adds a check that runs before the page navigates, whether the user clicked a link, a script
   * changed {@code location}, a form was submitted, or a server redirected. Return {@code false} to
   * cancel the navigation and stay on the current page. The check runs on the UI thread, so it
   * needs to return quickly.
   *
   * <p>Iframes are checked too, so an allowlist needs to include anything the page embeds.
   *
   * <p>Navigations started with {@link #navigate(String)} or {@link #setHTML(String)} do not trigger
   * this check.
   *
   * @param allow returns {@code true} to let the navigation go ahead based on the provided url
   */
  void onNavigate(@NonNull Predicate<String> allow);

  /**
   * Adds a listener that's called when the page asks for a new window, through a {@code
   * target="_blank"} link or {@code window.open}. The webview never opens a popup window itself.
   *
   * <p>Without any listener, links open in the default browser or mail client. Adding a listener
   * replaces that default, so you can open the URL in another {@code Webview}, in this one, or not
   * at all. Runs on the UI thread.
   *
   * @param listener receives the URL the page wanted to open
   */
  void onNewWindow(@NonNull Consumer<String> listener);

  /** Interface for configuring and instantiating {@link Webview} instances. */
  public interface Builder {

    /**
     * Sets the title of the webview window.
     *
     * @param title the window title
     * @return this builder
     */
    Builder title(String title);

    /**
     * Enables or disables browser developer tools, reached with right-click then Inspect.
     *
     * @param enableDeveloperTools {@code true} to enable them where the platform supports it
     * @return this builder
     */
    Builder enableDeveloperTools(boolean enableDeveloperTools);

    /**
     * Enables JS console redirection to {@link System.Logger}. Defaults to {@code false}.
     *
     * @param redirectConsole {@code true} to forward console output to the Java logger
     * @return this builder
     */
    Builder redirectConsole(boolean redirectConsole);

    /**
     * Attaches the webview to an existing native window handle.
     *
     * @param windowPointer a {@link MemorySegment} pointing to a native window handle
     * @return this builder
     */
    Builder windowPointer(MemorySegment windowPointer);

    /**
     * Sets the initial width of the window. Defaults to 800.
     *
     * @param width width in pixels
     * @return this builder
     */
    Builder width(int width);

    /**
     * Sets the initial height of the window. Defaults to 600.
     *
     * @param height height in pixels
     * @return this builder
     */
    Builder height(int height);

    /**
     * Sets the initial HTML content to be rendered.
     *
     * @param html raw HTML string
     * @return this builder
     */
    Builder html(String html);

    /**
     * Sets the initial URL for the webview to load.
     *
     * @param url the URL, such as "https://localhost:8080"
     * @return this builder
     */
    Builder navigate(String url);

    /**
     * Sets the {@code User-Agent} used from the first page load onwards. Defaults to the one the
     * platform's engine provides.
     *
     * @param userAgent the full user agent string
     * @return this builder
     * @see Webview#setUserAgent(String)
     */
    Builder userAgent(String userAgent);

    /**
     * Hides the window's contents from screen capture from the moment it opens. Defaults to {@code
     * false}.
     *
     * @param contentProtection {@code true} to hide the window from capture
     * @return this builder
     * @see Webview#setContentProtection(boolean)
     */
    Builder contentProtection(boolean contentProtection);

    /**
     * Creates the window without native OS decorations (title bar, borders, and minimize/maximize/
     * close buttons). Defaults to {@code false}. The window remains resizable via its edges.
     *
     * <p>With no native title bar to grab, pair this with {@link Webview#startWindowDrag()} to
     * build a draggable title bar of your own.
     *
     * @param borderless {@code true} to remove native window decorations
     * @return this builder
     */
    Builder borderless(boolean borderless);

    /**
     * Creates the window without native OS decorations, with optional retention of the native
     * window outline (drop shadow and thin border).
     *
     * <p>With {@code outline} set, only the title bar goes and the surrounding border and drop
     * shadow stay. Platform behaviour:
     *
     * <ul>
     *   <li><b>Windows</b> removes only the title bar area; the left, right, and bottom borders
     *       remain, preserving the DWM drop shadow and 1-px outline.
     *   <li><b>macOS</b> uses a transparent, hidden title bar so the native window shadow and
     *       border are retained while web content covers the full window area.
     *   <li>on <b>Linux</b> this has no effect.
     * </ul>
     *
     * @param borderless {@code true} to remove native window decorations
     * @param outline {@code true} to keep the native window outline when borderless
     * @return this builder
     */
    Builder borderless(boolean borderless, boolean outline);

    /**
     * Sets which elements of a drag region start a window drag in a borderless window, see {@link
     * DragRegionMode}. Defaults to {@link DragRegionMode#INHERIT_EXCEPT_CONTROLS}.
     *
     * @param mode the mode
     * @return this builder
     */
    Builder dragRegionMode(@NonNull DragRegionMode mode);

    /**
     * Lets a file that the user drops on the page open in the page, the way a browser does:
     * dropping an {@code .html} or {@code .pdf} file replaces the app with it. Defaults to {@code
     * false}, so a dropped file does nothing unless the page handles it itself or you listen with
     * {@link Webview#onFileDrop(java.util.function.Consumer)}.
     *
     * @param allow {@code true} to keep the behavior of a browser
     * @return this builder
     */
    Builder fileNavigation(boolean allow);

    /**
     * Allows the context menu of the page, see {@link Webview#setContextMenuEnabled(boolean)}.
     * Defaults to {@code true}.
     *
     * @param enabled {@code false} to block the menu of the web view
     * @return this builder
     */
    Builder contextMenu(boolean enabled);

    /**
     * Allows the shortcuts of a browser (reload, find, print, zoom, inspector keys), see {@link
     * Webview#setBrowserShortcutsEnabled(boolean)}. Defaults to {@code true}.
     *
     * @param enabled {@code false} to block them
     * @return this builder
     */
    Builder browserShortcuts(boolean enabled);

    /**
     * Names the application towards the desktop. On Linux this is the program name of GLib, which
     * the desktop matches with the {@code .desktop} file to show the right icon and name, in a
     * Flatpak usually the Flatpak id. It has to be set before the first window opens. Other
     * platforms ignore it. Not set by default.
     *
     * @param id for example {@code com.example.App}
     * @return this builder
     */
    Builder applicationId(@NonNull String id);

    /**
     * Decides what a page may do that needs permission, see {@link PermissionHandler}. Check
     * {@link Webview#isPermissionAndDownloadControlSupported()}.
     *
     * @param handler the decision, called on the UI thread
     * @return this builder
     */
    Builder onPermission(@NonNull PermissionHandler handler);

    /**
     * Decides what happens with the files that a page downloads, see {@link DownloadHandler}.
     * Check {@link Webview#isPermissionAndDownloadControlSupported()}.
     *
     * @param handler the decision, called on the UI thread
     * @return this builder
     */
    Builder onDownload(@NonNull DownloadHandler handler);

    /**
     * Marks this window as owned by {@code parent}, making it behave like a modal child/dialog
     * window.
     *
     * <p>The parent stops receiving mouse and keyboard input as soon as this window is built, and
     * gets it back when this window closes.
     *
     * @param parent the {@code Webview} that should be blocked while this window is open
     * @return this builder
     */
    Builder parent(Webview parent);

    /**
     * Marks this window as owned by {@code parent} and optionally locks their positions together.
     *
     * <p>With {@code moveParentWithChild} set, dragging the child moves the parent by the same
     * amount so the two stay visually locked.
     *
     * @param parent the {@code Webview} that should be blocked while this window is open
     * @param moveParentWithChild {@code true} to synchronise parent position with child
     * @return this builder
     */
    Builder parent(Webview parent, boolean moveParentWithChild);

    /**
     * Maximizes the window immediately after it is shown. Defaults to {@code false}.
     *
     * @param maximize {@code true} to start maximized
     * @return this builder
     */
    Builder maximize(boolean maximize);

    /**
     * Switches the window to fullscreen immediately after it is shown. Defaults to {@code false}.
     * Takes precedence over {@link #maximize(boolean)} when both are set.
     *
     * @param fullscreen {@code true} to start fullscreen
     * @return this builder
     */
    Builder fullscreen(boolean fullscreen);

    /**
     * Controls whether the maximize button is shown on the native title bar. Defaults to {@code
     * true}.
     *
     * <p>On Linux (GTK4) this has no effect.
     *
     * @param maximizable {@code false} to hide/disable the maximize button
     * @return this builder
     */
    Builder maximizable(boolean maximizable);

    /**
     * Sets the minimum size the user can resize the window to.
     *
     * @param width minimum width in pixels
     * @param height minimum height in pixels
     * @return this builder
     */
    Builder minSize(int width, int height);

    /**
     * Sets the maximum size the user can resize the window to.
     *
     * @param width maximum width in pixels
     * @param height maximum height in pixels
     * @return this builder
     */
    Builder maxSize(int width, int height);

    /**
     * Controls whether the user can resize the window. Defaults to {@code true}.
     *
     * <p>At {@code false} the window opens at the given {@link #width(int)} and {@link
     * #height(int)} and stays there, the same as calling {@link Webview#setFixedSize(int, int)}
     * right after build.
     *
     * @param resizable {@code false} to prevent user resizing
     * @return this builder
     */
    Builder resizable(boolean resizable);

    /**
     * Enables a transparent window background so web content with a transparent or semi-transparent
     * CSS background shows through to the desktop. Defaults to {@code false}.
     *
     * @param transparent {@code true} to enable transparency
     * @return this builder
     */
    Builder transparent(boolean transparent);

    /**
     * Lets the window follow the theme of the operating system: the title bar turns dark and light
     * with it, through {@link Webview#setDarkAppearance(boolean)}. Defaults to {@code false}, the
     * window then keeps what you set.
     *
     * <p>{@link Webview#onThemeChanged} reports the theme either way, so the app can decide for
     * itself.
     *
     * @param follow {@code true} to follow the system theme
     * @return this builder
     */
    Builder followSystemTheme(boolean follow);

    /**
     * Remembers size, maximized state and, where the system allows it, the position of the window
     * between runs: it is saved when the window closes and restored when the next one opens.
     * Defaults to {@code false}. Same as {@code rememberWindow("main")} when {@code true}.
     *
     * <p>Handy as a setting: {@code .rememberWindow(config.rememberWindow())}.
     *
     * @param remember {@code true} to remember the window
     * @return this builder
     * @see #rememberWindow(String)
     */
    Builder rememberWindow(boolean remember);

    /**
     * Remembers size, maximized state and, where the system allows it, the position of the window
     * under {@code id}, so an app with several windows keeps each one apart.
     *
     * <p>The state lives in {@code .jauri-webview/window-<id>.properties} in the {@linkplain
     * #dataDirectory(java.nio.file.Path) data directory} or, without one, in the home directory of
     * the user. A saved size that does not fit the screen any more is ignored, and a window with a
     * fixed size keeps it.
     *
     * <p>The position is restored on Windows. Wayland does not let apps place windows, and on macOS
     * it is not restored yet; size and maximized state work everywhere.
     *
     * @param id a name for this window, letters, digits, {@code - _ .}
     * @return this builder
     */
    Builder rememberWindow(@NonNull String id);

    /**
     * Colors the native title bar and the border of the window, see {@link TitleBar}. Ignored
     * where the system cannot do it.
     *
     * @param titleBar the colors
     * @return this builder
     */
    Builder titleBar(@NonNull TitleBar titleBar);

    /**
     * Sets how the corners of the window are drawn, see {@link CornerStyle}. Ignored where the
     * system cannot do it.
     *
     * @param cornerStyle the corners
     * @return this builder
     */
    Builder cornerStyle(@NonNull CornerStyle cornerStyle);

    /**
     * Sets the color behind the page, see {@link Webview#setBackgroundColor(int)}. Not set by
     * default. Ignored while the window is transparent or shows a backdrop.
     *
     * <pre>{@code
     * Webview.builder().backgroundColor(0x1E1E2E).html("<h1>Dark</h1>").build();
     * }</pre>
     *
     * @param rgb the color as {@code 0xRRGGBB}
     * @return this builder
     */
    Builder backgroundColor(int rgb);

    /**
     * Shows the buttons of the system, minimize, maximize and close, over the top right corner of a
     * {@linkplain #borderless(boolean) borderless} window, where your own title bar has room for
     * them. Defaults to {@code false}: a borderless window has no buttons of the system, you
     * draw them yourself or use {@code window.jauri.window}.
     *
     * <p>The buttons are the real ones: they look like those of every other window, change with the
     * theme, and the maximize button shows the snap layouts of Windows 11. The page does not get
     * the area under them, so keep it free. Two CSS variables on {@code <html>} tell how much
     * room that is, in CSS pixels: {@code --webview-controls-width} and {@code
     * --webview-controls-height}.
     *
     * <pre>{@code
     * header { padding-right: var(--webview-controls-width, 0px); }
     * }</pre>
     *
     * <p>This is a Windows feature and ignored elsewhere. It looks best together with a
     * {@linkplain #backdrop(Backdrop, Backdrop...) backdrop}.
     *
     * @param overlay {@code true} to show the buttons of the system
     * @return this builder
     */
    Builder titleBarOverlay(boolean overlay);

    /**
     * Shows a system material behind the page, like Mica on Windows 11 or vibrancy on macOS.
     * Defaults to {@link Backdrop#NONE}.
     *
     * <p>Name the materials of several platforms to get a native look on each: the first the system
     * supports wins. {@code backdrop(MICA, WINDOW_BACKGROUND)} gives Mica on Windows 11, window
     * vibrancy on macOS and a plain window elsewhere. {@link Backdrop#AUTO} stands for the best
     * material of the platform and is the short way to ask for a native look.
     *
     * <p>A backdrop makes the web view transparent by itself, so {@link #transparent(boolean)}
     * needs no extra call, and it wins over {@code transparent(false)}. Where the system has no
     * material from the list, the window is built as without a backdrop (not transparent either),
     * so the page keeps an ordinary background there. Asking for one single material that is
     * missing logs a warning, a list, {@code AUTO} and {@code NONE} do not. Check {@link
     * Webview#isBackdropSupported(Backdrop)} to choose another look.
     *
     * <p>The page must keep {@code html} and {@code body} transparent in CSS, or it hides the
     * material. While a material is shown, {@code <html>} carries the attribute {@code
     * data-backdrop="mica"} (the constant in lower case with hyphens, for example {@code
     * mica-alt} or {@code window-background}), and no attribute without one. The CSS can use it to
     * keep one page for all systems:
     *
     * <pre>{@code
     * html[data-backdrop] body { background: transparent; }
     * html:not([data-backdrop]) body { background: #1e1e1e; }
     * }</pre>
     *
     * @param first the material, or the first choice
     * @param fallbacks the choices after it, tried in order
     * @return this builder
     * @see Backdrop
     */
    Builder backdrop(@NonNull Backdrop first, @NonNull Backdrop... fallbacks);

    /**
     * Serves pages and files of an app scheme from Java instead of an HTTP server, like {@code
     * tauri://} in Tauri. Load them from {@link Webview#assetOrigin(String)}, for example {@code
     * navigate(Webview.assetOrigin("app") + "/index.html")}. Pages of the scheme count as a secure
     * context, and the response headers (for example a Content Security Policy) apply.
     *
     * @param scheme the scheme, lower-case letters, digits and {@code -}, starting with a letter
     *     (it is also a host name on Windows); not a scheme the browser already handles such as
     *     {@code http}
     * @param handler answers the requests on the UI thread
     * @return this builder
     * @throws IllegalArgumentException if the scheme is invalid or reserved
     * @throws UnsupportedOperationException if {@link Webview#assetsSupported()} is {@code false}
     */
    Builder assets(String scheme, WebviewAssetHandler handler);

    /**
     * Keeps the browser data (local storage, cookies, caches) of the webview in this folder
     * instead of the shared default, so every app has its own. Applies to Windows (WebView2 user
     * data folder) and Linux (WebKitGTK network session: data in the folder, caches in its {@code
     * cache} subfolder); macOS always keeps the data in the app's own WebKit container. Windows
     * that use the same folder share their data.
     *
     * @param directory the folder, created if missing
     * @return this builder
     */
    Builder dataDirectory(java.nio.file.Path directory);

    /**
     * Whether the window shows itself when the first page has loaded. Defaults to {@code true}.
     *
     * <p>Pass {@code false} to keep it hidden until you call {@link Webview#showWindow()}.
     *
     * @param showOnFirstLoad decide starting load behavior
     * @return this builder
     */
    Builder showOnFirstLoad(boolean showOnFirstLoad);

    /**
     * Builds the Webview.
     *
     * @return the configured Webview
     */
    Webview build();
  }
}
