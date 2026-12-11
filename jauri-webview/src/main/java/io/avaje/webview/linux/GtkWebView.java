package io.avaje.webview.linux;

import static java.lang.System.Logger.Level.ERROR;

import java.io.File;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicInteger;

import io.avaje.webview.Backdrop;
import io.avaje.webview.DownloadDecision;
import io.avaje.webview.DownloadRequest;
import io.avaje.webview.Permission;
import io.avaje.webview.PermissionDecision;
import io.avaje.webview.Webview;
import io.avaje.webview.WebviewAssetHandler;
import io.avaje.webview.WebviewBase;
import io.avaje.webview.WindowSize;

/**
 * Linux implementation using GTK4 + WebKitGTK 6.0 via FFM.
 *
 * <p>GTK is single threaded, so every GTK/WebKit call belongs on the thread that called gtk_init
 * (kept in gtkThread). Calls from elsewhere queue a Runnable and add a GLib idle source with
 * g_idle_add_full; drainDispatchQueue then runs it on the GTK thread at the next main-loop
 * iteration.
 *
 * <p>A second window created off the GTK thread sends its init the same way and waits on a
 * CountDownLatch.
 */
public final class GtkWebView extends WebviewBase {

  /** The logger of the library. */
  private static final System.Logger log = System.getLogger("io.avaje.webview");

  // JS bridge: window.webkit.messageHandlers.__webview__.postMessage(json)
  /** Name of the script message handler the page posts its calls to. */
  private static final String HANDLER_NAME = "__webview__";
  /** JavaScript function the init script uses to post a message to {@link #HANDLER_NAME}. */
  private static final String POST_FN =
      "function(message){return window.webkit.messageHandlers.__webview__.postMessage(message);}";

  // Owns the GTK main loop, and the only thread allowed to touch GTK.
  /** The thread that runs the GTK main loop; all GTK calls must happen on it. */
  private static volatile Thread gtkThread;
  /** Whether GTK was initialised by the first window. */
  private static volatile boolean gtkInitDone = false;
  /** Number of open windows; the application loop ends when it reaches zero. */
  private static final AtomicInteger openWindows = new AtomicInteger(0);
  // Arenas the GTK thread closes after an event-loop iteration. A window on another thread can't
  // close its own arena: windowClosedLatch is counted down from inside drainDispatchQueue, so the
  // GTK thread is still running in that arena when the latch unblocks. Once gMainContextIteration
  // returns, every dispatch callback is done and the stubs are idle.
  /** Arenas of closed windows, freed after the main loop ran once more so no callback uses a freed stub. */
  private static final ConcurrentLinkedQueue<Arena> pendingArenaClose =
      new ConcurrentLinkedQueue<>();

  /** The native {@code GtkWindow*}. */
  private volatile MemorySegment window;
  /** The native {@code WebKitWebView*}. */
  private volatile MemorySegment webView;
  /** The native {@code WebKitUserContentManager*}. */
  private volatile MemorySegment ucManager;

  // Set once the first page load has put the WebKitWebView into the window.
  private boolean contentAttached = false;
  /** Set once {@link #close()} ran. */
  private volatile boolean closed = false;
  /** Set when GTK destroyed the window. */
  private volatile boolean windowDestroyed = false;
  /** Released when the window is gone, so {@link #close()} can wait for it. */
  private final CountDownLatch windowClosedLatch = new CountDownLatch(1);

  /**
   * Dispatch queue shared by every window. Each window used to own its drain stub, but a
   * background thread can call dispatch() after its window closed, scheduling an idle source on a
   * stub whose arena was already freed. One stub in the global arena never goes away.
   */
  private static final ConcurrentLinkedQueue<Runnable> pendingDispatches =
      new ConcurrentLinkedQueue<>();

  /** GSourceFunc for g_idle_add_full that runs {@link #drainDispatchQueue} on the GTK thread. */
  private static final MemorySegment dispatchStub;

  static {
    try {
      final var drainMh =
          MethodHandles.lookup()
              .findStatic(
                  GtkWebView.class,
                  "drainDispatchQueue",
                  MethodType.methodType(int.class, MemorySegment.class));
      dispatchStub =
          Linker.nativeLinker().upcallStub(drainMh, GLib.GSOURCE_FUNC_DESC, Arena.global());
    } catch (NoSuchMethodException | IllegalAccessException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  /**
   * Arena that owns this window's Panama upcall stubs (destroyStub, msgStub, loadChangedStub).
   *
   * <p>Shared rather than confined so the GTK thread can close it once the event loop has exited
   * and no further callbacks can arrive, freeing the stub trampolines without waiting on GC.
   */
  private final Arena callbackArena = Arena.ofShared();

  // C function pointers (upcall stubs) wired to GLib/GTK signals
  /** Upcall stub for the native callback destroyStub. */
  private MemorySegment destroyStub;
  /** Upcall stub for the native callback msgStub. */
  private MemorySegment msgStub;
  /** Upcall stub for the native callback loadChangedStub. */
  private MemorySegment loadChangedStub;
  /** Upcall stub for the native callback decidePolicyStub. */
  private MemorySegment decidePolicyStub;
  /** Upcall stub for the native callback createStub. */
  private MemorySegment createStub;
  /** Upcall stub for the native callback closeRequestStub. */
  private MemorySegment closeRequestStub;
  /** Upcall stub for the native callback activeStub. */
  private MemorySegment activeStub;
  /** Upcall stub for the native callback realizeStub. */
  private MemorySegment realizeStub;
  /** Upcall stub for the native callback layoutStub. */
  private MemorySegment layoutStub;
  /** Upcall stub for the native callback stateStub. */
  private MemorySegment stateStub;
  /** Upcall stub for "load-failed" of the web view. */
  private MemorySegment loadFailedStub;
  /** Upcall stub for "web-process-terminated" of the web view. */
  private MemorySegment processTerminatedStub;

  /** Upcall stubs for "permission-request", "download-started" and "decide-destination". */
  private MemorySegment permissionStub;

  private MemorySegment downloadStartedStub;
  private MemorySegment decideDestinationStub;
  private MemorySegment networkSession = MemorySegment.NULL;

  /** Constant {@code initialWidth}. */
  private int initialWidth;
  private final Path dataDirectory; // null for WebKit's default network session
  /** Constant {@code initialHeight}. */
  private int initialHeight;

  /**
   * Creates the GTK window and the web view; has to run on the thread that will call {@code run()}.
   *
   * @param debug whether developer tools are enabled
   * @param redirectConsole whether the JavaScript console is forwarded to the Java logger
   * @param width the initial width in pixels
   * @param height the initial height in pixels
   * @param borderless whether the title bar is removed
   * @param outline whether a borderless window keeps its native border and shadow
   * @param transparent whether the window background is see-through
   * @param parentWindow the native parent window, or NULL
   * @param moveParentWithChild whether the parent follows when the child is dragged
   * @param dataDirectory the browser data folder, or {@code null}
   */
  public GtkWebView(
      boolean debug,
      boolean redirectConsole,
      int width,
      int height,
      boolean borderless,
      boolean outline,
      boolean transparent,
      MemorySegment parentWindow,
      boolean moveParentWithChild,
      Path dataDirectory) {
    super(redirectConsole, borderless, outline, transparent, parentWindow, moveParentWithChild);
    this.dataDirectory = dataDirectory;
    this.initialWidth = width;
    this.initialHeight = height;
    openWindows.incrementAndGet();

    if (gtkThread == null || gtkThread == Thread.currentThread()) {
      gtkThread = Thread.currentThread();
      applyDmabufWorkaround();
      initGtk();
      buildUpcallStubs();
      initWindowAndWebView(debug);
    } else {
      // A GTK loop is already running elsewhere, so send init to it.
      applyDmabufWorkaround();
      buildUpcallStubs();
      final var initLatch = new CountDownLatch(1);
      pendingDispatches.add(
          () -> {
            initWindowAndWebView(debug);
            initLatch.countDown();
          });
      GLib.gIdleAddFull(dispatchStub, MemorySegment.NULL, MemorySegment.NULL);
      try {
        initLatch.await();
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new RuntimeException("Interrupted waiting for GTK window init", e);
      }
    }
  }

  @Override
  public void run() {
    if (Thread.currentThread() == gtkThread) {
      // Hand-rolled main loop rather than gtk_main(), so the loop ends as soon as the last
      // window closes without needing gtk_main_quit(). NULL context is the thread-default one,
      // and mayBlock=1 parks in poll() until an event source is ready.
      while (openWindows.get() > 0) {
        GLib.gMainContextIteration(MemorySegment.NULL, 1);
        // Every dispatch callback has finished by now, so arenas queued by doGtkClose (which
        // runs inside drainDispatchQueue) are safe to close.
        Arena a;
        while ((a = pendingArenaClose.poll()) != null) a.close();
      }
    } else {
      // Off the GTK thread there is no loop to drive, so wait for the close.
      try {
        windowClosedLatch.await();
      } catch (final InterruptedException e) {
        Thread.currentThread().interrupt();
      }
    }
  }

  @Override
  public void close() {
    if (closed) {
      return;
    }
    closed = true;
    // GTK and GObject calls belong on the GTK thread whoever the caller is.
    if (Thread.currentThread() == gtkThread) {
      doGtkClose();
    } else {
      pendingDispatches.add(this::doGtkClose);
      GLib.gIdleAddFull(dispatchStub, MemorySegment.NULL, MemorySegment.NULL);
    }
  }

  /** Closes the window on the GTK thread. */
  private void doGtkClose() {
    saveWindowState();
    if (!windowDestroyed && window != null && window.address() != 0L) {
      LinuxFileDialog.cancelFor(window);
      final var surface = Gtk4.gtkNativeGetSurface(window);
      if (surface.address() != 0L) {
        GLib.gSignalHandlersDisconnectByFunc(surface, layoutStub);
        GLib.gSignalHandlersDisconnectByFunc(surface, stateStub);
      }
      GLib.gSignalHandlersDisconnectByFunc(window, closeRequestStub);
      GLib.gSignalHandlersDisconnectByFunc(window, activeStub);
      GLib.gSignalHandlersDisconnectByFunc(window, stateStub);
      GLib.gSignalHandlersDisconnectByFunc(window, realizeStub);
      Gtk4.gtkWidgetSetVisible(window, false);
      // "destroy" is emitted synchronously, so onWindowDestroy has already counted down
      // windowClosedLatch and decremented openWindows by the time this returns.
      Gtk4.gtkWindowDestroy(window);
    }
    if (webView != null && webView.address() != 0L) {
      // The web process can still deliver a script message or load event after this, and the
      // stubs those signals point at are freed once callbackArena closes. Unhook them first.
      GLib.gSignalHandlersDisconnectByFunc(ucManager, msgStub);
      GLib.gSignalHandlersDisconnectByFunc(webView, loadChangedStub);
      GLib.gSignalHandlersDisconnectByFunc(webView, loadFailedStub);
      GLib.gSignalHandlersDisconnectByFunc(webView, processTerminatedStub);
      GLib.gSignalHandlersDisconnectByFunc(webView, permissionStub);
      if (networkSession.address() != 0L) {
        GLib.gSignalHandlersDisconnectByFunc(networkSession, downloadStartedStub);
      }
      GLib.gSignalHandlersDisconnectByFunc(webView, decidePolicyStub);
      LinuxAssets.unregister(webView);
      // Balances the g_object_ref_sink in initWindowAndWebView. gtk_window_set_child() doesn't
      // take ownership, it holds its own ref through the widget hierarchy, which gtk_window_destroy
      // releases. The ref from the sink is ours, and without this the WebKitWebView leaks.
      GLib.gObjectUnref(webView);
      webView = MemorySegment.NULL;
    }
    // Closing the arena here would free memory the currently executing stub lives in, since this
    // runs inside drainDispatchQueue. Leave it to the GTK thread after the dispatch cycle ends.
    pendingArenaClose.add(callbackArena);
    if (parentWindow.address() != 0L) {
      Gtk4.gtkWidgetSetSensitive(parentWindow, true);
    }
  }

  @Override
  protected void setBackgroundColorImpl(int rgb) {
    // A transparent window leaves it to the desktop behind it
    if (closed || transparent || webView == null || webView.address() == 0L) {
      return;
    }
    WebKit6.webkitWebViewSetBackgroundColor(
        webView,
        ((rgb >> 16) & 0xFF) / 255f,
        ((rgb >> 8) & 0xFF) / 255f,
        (rgb & 0xFF) / 255f,
        1f);
  }

  @Override
  protected void openDevToolsImpl() {
    if (!closed && webView != null && webView.address() != 0L) {
      LinuxExtras.showInspector(webView);
    }
  }

  @Override
  protected void registerAssets(String scheme, WebviewAssetHandler handler) {
    dispatchImpl(() -> LinuxAssets.register(webView, scheme, handler));
  }

  @Override
  public MemorySegment nativeWindowPointer() {
    return window != null ? window : MemorySegment.NULL;
  }

  @Override
  protected void navigateImpl(String url) {
    if (closed) {
      return;
    }
    try (var a = Arena.ofConfined()) {
      WebKit6.webkitWebViewLoadUri(webView, a.allocateFrom(url));
    }
  }

  @Override
  protected void setZoomImpl(double factor) {
    if (!closed) {
      WebKit6.webkitWebViewSetZoomLevel(webView, factor);
    }
  }

  @Override
  protected void reloadImpl() {
    if (!closed) {
      WebKit6.webkitWebViewReload(webView);
    }
  }

  @Override
  protected String getPageUrlImpl() {
    return closed ? "" : currentUrl(webView);
  }

  private static String currentUrl(MemorySegment wv) {
    final var uri = WebKit6.webkitWebViewGetUri(wv);
    return uri.address() == 0L ? "" : uri.reinterpret(Long.MAX_VALUE).getString(0);
  }

  @Override
  protected void setUserAgentImpl(String userAgent) {
    if (closed) {
      return;
    }
    if (!isValidUserAgent(userAgent)) {
      log.log(
          System.Logger.Level.WARNING,
          "WebKitGTK ignores the user agent \"{0}\": it must follow RFC 7231, a product is token or"
              + " token/token, so \"A/B/1.0\" is refused. Use \"A-B/1.0\" or \"A/1.0 B/1.0\" instead.",
          userAgent);
    }
    try (var a = Arena.ofConfined()) {
      WebKit6.webkitSettingsSetUserAgent(
          WebKit6.webkitWebViewGetSettings(webView), a.allocateFrom(userAgent));
    }
  }

  @Override
  protected void setContentProtectionImpl(boolean enabled) {
    // Neither X11 nor Wayland lets a client hide its window from screen capture.
  }

  @Override
  protected void setTitleImpl(String title) {
    if (closed) {
      return;
    }
    try (var a = Arena.ofConfined()) {
      Gtk4.gtkWindowSetTitle(window, a.allocateFrom(title));
    }
  }

  @Override
  protected void setSizeImpl(int width, int height) {
    if (closed) {
      return;
    }
    // A non-resizable window ignores the default size, so flip it back first.
    Gtk4.gtkWindowSetResizable(window, true);
    // The content is attached after the first load with the initial size, keep what was asked.
    initialWidth = width;
    initialHeight = height;
    Gtk4.gtkWindowSetDefaultSize(window, width, height);
  }

  @Override
  protected void showFileDialogImpl(
      DialogMode mode,
      @org.jspecify.annotations.Nullable String title,
      java.nio.file.@org.jspecify.annotations.Nullable Path directory,
      @org.jspecify.annotations.Nullable String suggestedName,
      java.util.List<io.avaje.webview.FileFilter> filters,
      java.util.function.Consumer<java.util.List<java.nio.file.Path>> done) {
    LinuxFileDialog.show(
        window,
        switch (mode) {
          case OPEN -> LinuxFileDialog.Kind.OPEN;
          case OPEN_MANY -> LinuxFileDialog.Kind.OPEN_MANY;
          case SAVE -> LinuxFileDialog.Kind.SAVE;
          case FOLDER -> LinuxFileDialog.Kind.FOLDER;
        },
        title,
        directory,
        suggestedName,
        filters,
        done);
  }

  @Override
  protected void setMinSizeImpl(int width, int height) {
    if (closed) {
      return;
    }
    Gtk4.gtkWidgetSetSizeRequest(webView, width, height);
  }

  @Override
  protected void setMaxSizeImpl(int width, int height) {
    // GTK4 dropped geometry hints, and there is no replacement short of a custom
    // size-allocate handler.
  }

  @Override
  protected void disableMaximizeImpl() {
    // No GTK4 API disables only the maximize button, short of subclassing or CSS hacks.
  }

  @Override
  protected void setFixedSizeImpl(int width, int height) {
    if (closed) {
      return;
    }
    Gtk4.gtkWindowSetResizable(window, false);
    Gtk4.gtkWindowSetDefaultSize(window, width, height);
  }

  @Override
  protected void setHtmlImpl(String html) {
    if (closed) {
      return;
    }
    try (var a = Arena.ofConfined()) {
      WebKit6.webkitWebViewLoadHtml(webView, a.allocateFrom(html), MemorySegment.NULL);
    }
  }

  @Override
  protected void evalImpl(String js) {
    if (closed || webView == null || webView.address() == 0L) {
      return;
    }
    // webkit_web_view_evaluate_javascript needs a loaded page, and aborts the WebKit process
    // through g_return_val_if_fail without one. get_uri() is NULL until then, so it makes a cheap
    // guard.
    final var uri = WebKit6.webkitWebViewGetUri(webView);
    if (uri.address() == 0L) {
      return;
    }
    try (var a = Arena.ofConfined()) {
      WebKit6.webkitWebViewEvaluateJavascript(webView, a.allocateFrom(js), -1L);
    }
  }

  @Override
  protected boolean onUIThread() {
    return Thread.currentThread() == gtkThread;
  }

  @Override
  protected void dispatchImpl(Runnable r) {
    if (Thread.currentThread() == gtkThread) {
      r.run();
    } else {
      // Hand it to the GTK thread through GLib.
      pendingDispatches.add(r);
      GLib.gIdleAddFull(dispatchStub, MemorySegment.NULL, MemorySegment.NULL);
    }
  }

  @Override
  protected void nativeAddUserScript(String js) {
    if (closed) {
      return;
    }
    try (var a = Arena.ofConfined()) {
      final var script =
          WebKit6.webkitUserScriptNew(
              a.allocateFrom(js),
              WebKit6.WEBKIT_USER_CONTENT_INJECT_TOP_FRAME,
              WebKit6.WEBKIT_USER_SCRIPT_INJECT_AT_DOCUMENT_START);
      WebKit6.webkitUcmAddScript(ucManager, script);
      // The UCM took its own reference, so drop ours and let it hold the script alive.
      WebKit6.webkitUserScriptUnref(script);
    }
  }

  @Override
  protected void nativeRemoveAllUserScripts() {
    if (closed) {
      return;
    }
    WebKit6.webkitUcmRemoveAllScripts(ucManager);
  }

  /** Linux has no system material to ask for, the compositor decides about blur. */
  @Override
  protected void setBackdropImpl(Backdrop backdrop) {}

  @Override
  public void setDarkAppearance(boolean shouldAppearDark) {
    dispatchImpl(() -> LinuxHelper.setWindowAppearance(this, shouldAppearDark));
  }

  @Override
  public Webview maximizeWindow() {
    dispatchImpl(() -> LinuxHelper.maximizeWindow(this));
    return this;
  }

  @Override
  public Webview unmaximizeWindow() {
    dispatchImpl(() -> LinuxHelper.unmaximizeWindow(this));
    return this;
  }

  @Override
  public boolean isMaximized() {
    return LinuxHelper.isMaximized(this);
  }

  @Override
  public Webview fullscreen() {
    dispatchImpl(() -> LinuxHelper.fullscreen(this));
    return this;
  }

  @Override
  public Webview minimizeWindow() {
    dispatchImpl(() -> LinuxHelper.minimizeWindow(this));
    return this;
  }

  @Override
  public boolean isHidden() {
    return LinuxHelper.isHidden(this);
  }

  @Override
  protected void startWindowDragImpl() {
    LinuxHelper.startWindowDrag(this);
  }

  @Override
  protected void showWindowImpl() {
    if (!closed && contentAttached) {
      Gtk4.gtkWindowPresent(window);
    }
  }

  @Override
  protected void hideWindowImpl() {
    if (!closed && contentAttached) {
      Gtk4.gtkWidgetSetVisible(window, false);
    }
  }

  @Override
  protected void restoreWindowImpl() {
    // gtk_window_present also un-minimizes, but would show a hidden window as well.
    if (!closed && contentAttached && visibleRequested) {
      Gtk4.gtkWindowPresent(window);
    }
  }

  @Override
  protected boolean isMinimizedImpl() {
    if (closed) {
      return false;
    }
    final var surface = Gtk4.gtkNativeGetSurface(window);
    return surface.address() != 0L
        && (Gtk4.gdkToplevelGetState(surface) & Gtk4.GDK_TOPLEVEL_STATE_MINIMIZED) != 0;
  }

  @Override
  protected void setResizableImpl(boolean resizable) {
    if (!closed) {
      Gtk4.gtkWindowSetResizable(window, resizable);
    }
  }

  @Override
  protected void exitFullscreenImpl() {
    if (!closed) {
      Gtk4.gtkWindowUnfullscreen(window);
    }
  }

  @Override
  protected boolean isFullscreenImpl() {
    return !closed && Gtk4.gtkWindowIsFullscreen(window);
  }

  @Override
  protected void focusWindowImpl() {
    if (!closed && contentAttached && visibleRequested) {
      Gtk4.gtkWindowPresent(window);
    }
  }

  @Override
  protected WindowSize getSizeImpl() {
    if (!closed && contentAttached) {
      final var width = Gtk4.gtkWidgetGetWidth(window);
      if (width > 0) {
        return new WindowSize(width, Gtk4.gtkWidgetGetHeight(window));
      }
    }
    if (!closed) {
      final var size = Gtk4.gtkWindowGetDefaultSize(window);
      if (size[0] > 0 && size[1] > 0) {
        return new WindowSize(size[0], size[1]);
      }
    }
    return new WindowSize(initialWidth, initialHeight);
  }

  @Override
  public void setIcon(Path path) {
    // GTK4 dropped file-based window icons. gtk_window_set_icon_name() takes a theme name, not
    // a path, and the app icon comes from the .desktop file.
  }

  /**
   * GSourceFunc callback that drains the pending dispatch queue on the GTK main thread. Returns
   * G_SOURCE_REMOVE (0) since every dispatch() adds its own idle source.
   */
  @SuppressWarnings("unused")
  public static int drainDispatchQueue(MemorySegment ignoredData) {
    Runnable r;
    while ((r = pendingDispatches.poll()) != null) r.run();
    return 0; // G_SOURCE_REMOVE
  }

  /** "destroy" signal handler for the GtkWindow after the window is torn down. */
  @SuppressWarnings("unused")
  public void onWindowDestroy(MemorySegment widget, MemorySegment ignoredData) {
    window = MemorySegment.NULL;
    windowDestroyed = true;
    openWindows.decrementAndGet();
    windowClosedLatch.countDown();
  }

  /**
   * "close-request" signal, raised by the window manager's close button or a shortcut such as
   * Alt+F4. Always stops GTK's default handler and closes through {@link #close()} instead, so a
   * user close gets the same cleanup as a programmatic one.
   *
   * @return {@code 1} (TRUE) so GTK doesn't destroy the window itself
   */
  @SuppressWarnings("unused")
  public int onCloseRequest(MemorySegment widget, MemorySegment ignoredData) {
    if (fireCloseRequested()) {
      close();
    }
    return 1;
  }

  /** "notify::is-active" signal: the window gained or lost keyboard focus. */
  @SuppressWarnings("unused")
  public void onActiveChanged(MemorySegment object, MemorySegment pspec, MemorySegment data) {
    if (!closed) {
      fireFocusChanged(Gtk4.gtkWindowIsActive(window));
    }
  }

  /**
   * "load-failed" signal of the web view: {@code gboolean(*)(WebKitWebView*, WebKitLoadEvent,
   * const char* failing_uri, GError*, gpointer)}. A {@code GError} is {@code {guint32 domain; gint
   * code; gchar* message}}. Returns {@code FALSE} so WebKit shows its own error page as before.
   */
  @SuppressWarnings("unused")
  public int onLoadFailed(
      MemorySegment view, int event, MemorySegment uri, MemorySegment error, MemorySegment data) {
    try {
      final var err = error.reinterpret(16);
      final var code = err.get(java.lang.foreign.ValueLayout.JAVA_INT, 4);
      // 302 is a cancelled load, 102 a load that a policy decision (onNavigate) interrupted
      if (code != 302 && code != 102) {
        final var message = err.get(java.lang.foreign.ValueLayout.ADDRESS, 8);
        fireLoadFailed(
            uri.address() == 0L ? "" : uri.reinterpret(4096).getString(0),
            code,
            message.address() == 0L ? "" : message.reinterpret(4096).getString(0));
      }
    } catch (final Throwable t) {
      log.log(System.Logger.Level.ERROR, "load-failed handler failed", t);
    }
    return 0;
  }

  /**
   * "web-process-terminated" signal: {@code void(*)(WebKitWebView*,
   * WebKitWebProcessTerminationReason, gpointer)}.
   */
  @SuppressWarnings("unused")
  public void onProcessTerminated(MemorySegment view, int reason, MemorySegment data) {
    fireCrashed(
        switch (reason) {
          case 0 -> "web process crashed";
          case 1 -> "web process exceeded its memory limit";
          case 2 -> "web process terminated by the app";
          default -> "web process terminated";
        });
  }

  /** "permission-request": the page asks for something, the app may decide. */
  @SuppressWarnings("unused")
  public int onPermissionRequest(MemorySegment wv, MemorySegment request, MemorySegment data) {
    try {
      final var type = GLib.gTypeNameFromInstance(request);
      final Permission permission =
          switch (type) {
            case "WebKitUserMediaPermissionRequest" ->
                WebKit6.webkitUserMediaIsForVideo(request)
                    ? Permission.CAMERA
                    : Permission.MICROPHONE;
            case "WebKitGeolocationPermissionRequest" -> Permission.GEOLOCATION;
            case "WebKitNotificationPermissionRequest" -> Permission.NOTIFICATIONS;
            default -> Permission.OTHER;
          };
      final var uri = WebKit6.webkitWebViewGetUri(wv);
      final var origin = uri.address() == 0L ? "" : uri.reinterpret(Long.MAX_VALUE).getString(0);
      switch (decidePermission(origin, permission)) {
        case ALLOW -> {
          WebKit6.webkitPermissionRequestAllow(request);
          return 1;
        }
        case DENY -> {
          WebKit6.webkitPermissionRequestDeny(request);
          return 1;
        }
        default -> {
          return 0;
        }
      }
    } catch (final Throwable t) {
      log.log(ERROR, "permission-request failed", t);
      return 0;
    }
  }

  /** "download-started" of the network session: hooks the destination decision, if the app has one. */
  @SuppressWarnings("unused")
  public void onDownloadStarted(MemorySegment session, MemorySegment download, MemorySegment data) {
    if (downloadHandler == null) {
      return;
    }
    GLib.gSignalConnect(download, "decide-destination", decideDestinationStub, MemorySegment.NULL);
  }

  /** "decide-destination" of a download: where does the file go. */
  @SuppressWarnings("unused")
  public int onDecideDestination(
      MemorySegment download, MemorySegment suggestedName, MemorySegment data) {
    try {
      final var name =
          suggestedName.address() == 0L
              ? "download"
              : suggestedName.reinterpret(Long.MAX_VALUE).getString(0);
      final var decision =
          decideDownload(
              new DownloadRequest(
                  WebKit6.webkitDownloadUri(download), name, WebKit6.webkitDownloadMimeType(download)));
      if (decision.action() == DownloadDecision.Action.CANCEL) {
        WebKit6.webkitDownloadCancel(download);
        return 1;
      }
      final Path target;
      if (decision.action() == DownloadDecision.Action.SAVE) {
        target = decision.path().toAbsolutePath();
        java.nio.file.Files.deleteIfExists(target);
      } else {
        target = uniqueInDownloads(name);
      }
      final var parent = target.getParent();
      if (parent != null) {
        java.nio.file.Files.createDirectories(parent);
      }
      WebKit6.webkitDownloadSetDestination(download, target.toString());
      return 1;
    } catch (final Throwable t) {
      log.log(ERROR, "decide-destination failed", t);
      return 0;
    }
  }

  /** The downloads folder of the user, with a name that is not taken yet. */
  private static Path uniqueInDownloads(String name) {
    final var safe = Path.of(name).getFileName().toString();
    final var folder = Path.of(System.getProperty("user.home"), "Downloads");
    var candidate = folder.resolve(safe);
    final var dot = safe.lastIndexOf('.');
    final var stem = dot > 0 ? safe.substring(0, dot) : safe;
    final var ext = dot > 0 ? safe.substring(dot) : "";
    for (int i = 1; java.nio.file.Files.exists(candidate); i++) {
      candidate = folder.resolve(stem + " (" + i + ")" + ext);
    }
    return candidate;
  }

  /**
   * "notify::maximized" and "notify::fullscreened" of the window and "notify::state" of its
   * surface: the window state may have changed.
   */
  @SuppressWarnings("unused")
  public void onStateChanged(MemorySegment object, MemorySegment pspec, MemorySegment data) {
    if (!closed) {
      fireWindowStateMaybeChanged();
    }
  }

  /**
   * "realize" signal: the window now has a {@code GdkSurface}, whose "layout" signal reports every
   * size change (user resize, maximize, tiling) that GTK4 no longer exposes on the window itself.
   */
  @SuppressWarnings("unused")
  public void onWindowRealize(MemorySegment widget, MemorySegment ignoredData) {
    final var surface = Gtk4.gtkNativeGetSurface(window);
    if (surface.address() != 0L) {
      GLib.gSignalHandlersDisconnectByFunc(surface, layoutStub);
      GLib.gSignalConnect(surface, "layout", layoutStub, MemorySegment.NULL);
      // minimized is a state of the surface; GTK has no property for it on the window
      GLib.gSignalHandlersDisconnectByFunc(surface, stateStub);
      GLib.gSignalConnect(surface, "notify::state", stateStub, MemorySegment.NULL);
    }
  }

  /**
   * "layout" signal on the window's surface. The surface size includes the shadow, so the window's
   * allocation is read instead, from an idle callback that runs once GTK has allocated the widgets
   * for the new size.
   *
   * @param width the initial width in pixels
   * @param height the initial height in pixels
   */
  @SuppressWarnings("unused")
  public void onSurfaceLayout(MemorySegment surface, int width, int height, MemorySegment data) {
    pendingDispatches.add(
        () -> {
          if (!closed && contentAttached) {
            final var size = getSizeImpl();
            fireResized(size.width(), size.height());
          }
        });
    GLib.gIdleAddFull(dispatchStub, MemorySegment.NULL, MemorySegment.NULL);
  }

  /**
   * "script-message-received" signal on WebKitUserContentManager. jsValue is a JavaScriptCore
   * JSCValue wrapping the JS argument to postMessage().
   */
  @SuppressWarnings("unused")
  public void onScriptMessage(MemorySegment manager, MemorySegment jsValue, MemorySegment data) {
    onMessage(WebKit6.jscValueToString(jsValue));
  }

  /**
   * Shows the window the first time {@code WEBKIT_LOAD_FINISHED} fires so it only appears once
   * content is ready.
   *
   * @param wv the {@code WKWebView}
   */
  @SuppressWarnings("unused")
  public void onLoadChanged(MemorySegment wv, int loadEvent, MemorySegment data) {
    if (loadEvent == WebKit6.WEBKIT_LOAD_FINISHED) {
      attachContent(initialWidth, initialHeight);
      firePageLoaded(currentUrl(wv));
    }
  }

  /**
   * called before every navigation and new window request. Hands both to the {@code onNavigate} and
   * {@code onNewWindow} plumbing in {@code WebviewBase}, and leaves response decisions to WebKit.
   *
   * @return 1 when this handler made the decision, 0 to let WebKit decide
   * @param wv the {@code WKWebView}
   */
  @SuppressWarnings("unused")
  public int onDecidePolicy(
      MemorySegment wv, MemorySegment decision, int type, MemorySegment data) {
    try {
      if (type == WebKit6.WEBKIT_POLICY_DECISION_NEW_WINDOW) {
        WebKit6.webkitPolicyDecisionIgnore(decision);
        fireNewWindowRequested(WebKit6.webkitNavigationDecisionUri(decision));
        return 1;
      }
      if (type == WebKit6.WEBKIT_POLICY_DECISION_NAVIGATION
          && !fireNavigationRequested(WebKit6.webkitNavigationDecisionUri(decision))) {
        WebKit6.webkitPolicyDecisionIgnore(decision);
        return 1;
      }
    } catch (final Throwable t) {
      log.log(ERROR, "decide-policy handler failed", t);
    }
    return 0;
  }

  /**
   * Called when the page runs {@code window.open}. Passes the URL to the {@code onNewWindow}
   * listeners and never opens the popup.
   *
   * @return always {@code NULL}, so WebKit opens nothing
   * @param wv the {@code WKWebView}
   */
  @SuppressWarnings("unused")
  public MemorySegment onCreate(MemorySegment wv, MemorySegment action, MemorySegment data) {
    try {
      fireNewWindowRequested(WebKit6.webkitNavigationActionUri(action));
    } catch (final Throwable t) {
      log.log(ERROR, "create handler failed", t);
    }
    return MemorySegment.NULL;
  }

  /**
   * NVIDIA GPUs can crash WebKitGTK's DMABuf renderer, on X11 and on Wayland, so set
   * WEBKIT_DISABLE_DMABUF_RENDERER=1 before GTK starts unless it is already set. On Wayland the
   * explicit sync of the NVIDIA driver is switched off too (__NV_DISABLE_EXPLICIT_SYNC=1), unless
   * that variable is set. An application that wants the renderer sets the variable to {@code 0}.
   *
   * <p>Has to go through POSIX {@code setenv()}: WebKitGTK reads it with {@code getenv()} at the C
   * level, where a Java-side property or process environment change never shows up.
   */
  private static void applyDmabufWorkaround() {
    // Machines without the NVIDIA driver loaded are unaffected.
    if (!new File("/sys/module/nvidia").isDirectory()) {
      return;
    }
    final var wayland =
        System.getenv("WAYLAND_DISPLAY") != null
            || "wayland".equalsIgnoreCase(System.getenv("XDG_SESSION_TYPE"));
    try {
      final var libc = SymbolLookup.libraryLookup("libc.so.6", Arena.global());
      final var setenv =
          Linker.nativeLinker()
              .downcallHandle(
                  libc.find("setenv").orElseThrow(),
                  FunctionDescriptor.of(
                      ValueLayout.JAVA_INT,
                      ValueLayout.ADDRESS,
                      ValueLayout.ADDRESS,
                      ValueLayout.JAVA_INT));
      try (var a = Arena.ofConfined()) {
        if (System.getenv("WEBKIT_DISABLE_DMABUF_RENDERER") == null) {
          final var _ =
              (int)
                  setenv.invokeExact(
                      a.allocateFrom("WEBKIT_DISABLE_DMABUF_RENDERER"), a.allocateFrom("1"), 1);
        }
        if (wayland && System.getenv("__NV_DISABLE_EXPLICIT_SYNC") == null) {
          final var _ =
              (int)
                  setenv.invokeExact(
                      a.allocateFrom("__NV_DISABLE_EXPLICIT_SYNC"), a.allocateFrom("1"), 1);
        }
      }
    } catch (final Throwable ignored) {
    }
  }

  /**
   * Sets the GLib program name, which the desktop uses as the application id of the window.
   *
   * @param id the application id
   */
  public static void setApplicationId(String id) {
    try {
      final var glib = SymbolLookup.libraryLookup("libglib-2.0.so.0", Arena.global());
      final var symbol = glib.find("g_set_prgname");
      if (symbol.isEmpty()) {
        return;
      }
      final var setName =
          Linker.nativeLinker()
              .downcallHandle(symbol.get(), FunctionDescriptor.ofVoid(ValueLayout.ADDRESS));
      try (var a = Arena.ofConfined()) {
        setName.invokeExact(a.allocateFrom(id));
      }
    } catch (final Throwable ignored) {
    }
  }

  /** Initialises GTK once and starts the thread that owns the main loop. */
  private static void initGtk() {
    if (gtkInitDone) {
      return;
    }
    if (!Gtk4.gtkInitCheck()) {
      throw new RuntimeException("gtk_init_check() failed, no display?");
    }
    gtkInitDone = true;
  }

  /** Builds the three C function pointer stubs used as GLib/GTK signal callbacks. */
  private void buildUpcallStubs() {
    final var linker = Linker.nativeLinker();
    final var lookup = MethodHandles.lookup();
    try {
      // "destroy" signal: void(*)(GtkWidget*, gpointer)
      final var destroyMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onWindowDestroy",
                  MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      destroyStub = linker.upcallStub(destroyMh, Gtk4.DESTROY_SIGNAL_DESC, callbackArena);

      // "script-message-received": void(*)(WebKitUserContentManager*, JSCValue*, gpointer)
      final var msgMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onScriptMessage",
                  MethodType.methodType(
                      void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      msgStub = linker.upcallStub(msgMh, WebKit6.SCRIPT_MESSAGE_RECEIVED_DESC, callbackArena);

      // "load-changed": void(*)(WebKitWebView*, WebKitLoadEvent, gpointer)
      final var loadMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onLoadChanged",
                  MethodType.methodType(
                      void.class, MemorySegment.class, int.class, MemorySegment.class))
              .bindTo(this);
      loadChangedStub = linker.upcallStub(loadMh, WebKit6.LOAD_CHANGED_DESC, callbackArena);

      final var loadFailedMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onLoadFailed",
                  MethodType.methodType(
                      int.class,
                      MemorySegment.class,
                      int.class,
                      MemorySegment.class,
                      MemorySegment.class,
                      MemorySegment.class))
              .bindTo(this);
      loadFailedStub =
          linker.upcallStub(
              loadFailedMh,
              FunctionDescriptor.of(
                  java.lang.foreign.ValueLayout.JAVA_INT,
                  java.lang.foreign.ValueLayout.ADDRESS,
                  java.lang.foreign.ValueLayout.JAVA_INT,
                  java.lang.foreign.ValueLayout.ADDRESS,
                  java.lang.foreign.ValueLayout.ADDRESS,
                  java.lang.foreign.ValueLayout.ADDRESS),
              callbackArena);

      final var terminatedMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onProcessTerminated",
                  MethodType.methodType(
                      void.class, MemorySegment.class, int.class, MemorySegment.class))
              .bindTo(this);
      processTerminatedStub =
          linker.upcallStub(
              terminatedMh,
              FunctionDescriptor.ofVoid(
                  java.lang.foreign.ValueLayout.ADDRESS,
                  java.lang.foreign.ValueLayout.JAVA_INT,
                  java.lang.foreign.ValueLayout.ADDRESS),
              callbackArena);

      final var permissionMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onPermissionRequest",
                  MethodType.methodType(
                      int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      final var threePointers =
          FunctionDescriptor.of(
              ValueLayout.JAVA_INT,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS,
              ValueLayout.ADDRESS);
      permissionStub = linker.upcallStub(permissionMh, threePointers, callbackArena);
      final var downloadStartedMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onDownloadStarted",
                  MethodType.methodType(
                      void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      downloadStartedStub =
          linker.upcallStub(
              downloadStartedMh,
              FunctionDescriptor.ofVoid(
                  ValueLayout.ADDRESS, ValueLayout.ADDRESS, ValueLayout.ADDRESS),
              callbackArena);
      final var decideDestinationMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onDecideDestination",
                  MethodType.methodType(
                      int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      decideDestinationStub = linker.upcallStub(decideDestinationMh, threePointers, callbackArena);

      // "decide-policy": gboolean(*)(WebKitWebView*, WebKitPolicyDecision*, type, gpointer)
      final var policyMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onDecidePolicy",
                  MethodType.methodType(
                      int.class,
                      MemorySegment.class,
                      MemorySegment.class,
                      int.class,
                      MemorySegment.class))
              .bindTo(this);
      decidePolicyStub = linker.upcallStub(policyMh, WebKit6.DECIDE_POLICY_DESC, callbackArena);

      // "create": GtkWidget*(*)(WebKitWebView*, WebKitNavigationAction*, gpointer)
      final var createMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onCreate",
                  MethodType.methodType(
                      MemorySegment.class,
                      MemorySegment.class,
                      MemorySegment.class,
                      MemorySegment.class))
              .bindTo(this);
      createStub = linker.upcallStub(createMh, WebKit6.CREATE_DESC, callbackArena);

      // "close-request": gboolean(*)(GtkWindow*, gpointer)
      final var closeMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onCloseRequest",
                  MethodType.methodType(int.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      closeRequestStub =
          linker.upcallStub(closeMh, Gtk4.CLOSE_REQUEST_SIGNAL_DESC, callbackArena);

      // "notify::is-active": void(*)(GObject*, GParamSpec*, gpointer)
      final var activeMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onActiveChanged",
                  MethodType.methodType(
                      void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      activeStub = linker.upcallStub(activeMh, Gtk4.NOTIFY_SIGNAL_DESC, callbackArena);

      final var stateMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onStateChanged",
                  MethodType.methodType(
                      void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      stateStub = linker.upcallStub(stateMh, Gtk4.NOTIFY_SIGNAL_DESC, callbackArena);

      // "realize": void(*)(GtkWidget*, gpointer)
      final var realizeMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onWindowRealize",
                  MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      realizeStub = linker.upcallStub(realizeMh, Gtk4.DESTROY_SIGNAL_DESC, callbackArena);

      // "layout" on GdkSurface: void(*)(GdkSurface*, gint, gint, gpointer)
      final var layoutMh =
          lookup
              .findVirtual(
                  GtkWebView.class,
                  "onSurfaceLayout",
                  MethodType.methodType(
                      void.class, MemorySegment.class, int.class, int.class, MemorySegment.class))
              .bindTo(this);
      layoutStub = linker.upcallStub(layoutMh, Gtk4.LAYOUT_SIGNAL_DESC, callbackArena);
    } catch (NoSuchMethodException | IllegalAccessException e) {
      throw new RuntimeException("Failed to build upcall stubs", e);
    }
  }

  /**
   * Creates the native window and web view and wires the callbacks.
   *
   * @param debug whether developer tools are enabled
   */
  private void initWindowAndWebView(boolean debug) {
    window = Gtk4.gtkWindowNew();
    if (borderless) {
      if (outline) {
        Gtk4.gtkWindowHideTitlebar(window);
      } else {
        Gtk4.gtkWindowSetDecorated(window, false);
      }
    }
    if (transparent) {
      Gtk4.gtkMakeWindowTransparent(window);
    }
    GLib.gSignalConnect(window, "destroy", destroyStub, MemorySegment.NULL);
    GLib.gSignalConnect(window, "close-request", closeRequestStub, MemorySegment.NULL);
    GLib.gSignalConnect(window, "notify::is-active", activeStub, MemorySegment.NULL);
    GLib.gSignalConnect(window, "notify::maximized", stateStub, MemorySegment.NULL);
    GLib.gSignalConnect(window, "notify::fullscreened", stateStub, MemorySegment.NULL);
    GLib.gSignalConnect(window, "realize", realizeStub, MemorySegment.NULL);
    if (parentWindow.address() != 0L) {
      Gtk4.gtkWindowSetTransientFor(window, parentWindow);
      if (moveParentWithChild) {
        Gtk4.gtkWindowSetModal(window, true);
      }
      Gtk4.gtkWidgetSetSensitive(parentWindow, false);
    }

    webView =
        dataDirectory == null
            ? WebKit6.webkitWebViewNew()
            : LinuxExtras.webViewWithDataDirectory(dataDirectory);
    // webkit_web_view_new() hands back a floating reference. Sinking it clears the floating flag
    // and leaves a normal +1 ref owned by us.
    GLib.gObjectRefSink(webView);
    if (transparent) {
      WebKit6.webkitWebViewSetBackgroundColor(webView, 0f, 0f, 0f, 0f);
    }

    ucManager = WebKit6.webkitWebViewGetUserContentManager(webView);
    try (var a = Arena.ofConfined()) {
      // Registered before any load so window.webkit.messageHandlers.__webview__ is there from
      // the first navigation. world=NULL is the default script world, shared with page content.
      WebKit6.webkitUcmRegisterHandler(ucManager, a.allocateFrom(HANDLER_NAME));
    }
    // The "::detail" suffix limits this connection to a matching handler name, which is how
    // WebKitGTK
    // routes several named handlers through one signal.
    GLib.gSignalConnect(
        ucManager, "script-message-received::" + HANDLER_NAME, msgStub, MemorySegment.NULL);

    final var settings = WebKit6.webkitWebViewGetSettings(webView);
    WebKit6.webkitSettingsSetJsClipboard(settings, true);
    if (debug) {
      WebKit6.webkitSettingsSetConsoleToStdout(settings, true);
      WebKit6.webkitSettingsSetDevExtras(settings, true);
    }

    GLib.gSignalConnect(webView, "load-changed", loadChangedStub, MemorySegment.NULL);
    GLib.gSignalConnect(webView, "load-failed", loadFailedStub, MemorySegment.NULL);
    GLib.gSignalConnect(webView, "web-process-terminated", processTerminatedStub, MemorySegment.NULL);
    GLib.gSignalConnect(webView, "decide-policy", decidePolicyStub, MemorySegment.NULL);
    GLib.gSignalConnect(webView, "permission-request", permissionStub, MemorySegment.NULL);
    networkSession = WebKit6.webkitWebViewGetNetworkSession(webView);
    if (networkSession.address() != 0L) {
      GLib.gSignalConnect(networkSession, "download-started", downloadStartedStub, MemorySegment.NULL);
    }
    GLib.gSignalConnect(webView, "create", createStub, MemorySegment.NULL);
    setupJsBridge(POST_FN);
  }

  /**
   * Puts the web view into the window once the first page has loaded or failed, and shows the
   * window unless {@link #hideWindow()} asked otherwise.
   *
   * @param width the initial width in pixels
   * @param height the initial height in pixels
   */
  private void attachContent(int width, int height) {
    if (contentAttached) {
      return;
    }
    Gtk4.gtkWindowSetDefaultSize(window, width, height);
    Gtk4.gtkWindowSetChild(window, webView);
    Gtk4.gtkWidgetSetVisible(webView, true);
    Gtk4.gtkWidgetGrabFocus(webView);
    if (visibleRequested) {
      Gtk4.gtkWidgetSetVisible(window, true);
    }
    contentAttached = true;
  }
}
