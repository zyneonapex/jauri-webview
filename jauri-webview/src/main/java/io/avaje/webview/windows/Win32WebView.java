package io.avaje.webview.windows;

import static java.lang.System.Logger.Level.ERROR;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.BooleanSupplier;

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
 * Windows WebView2 implementation.
 *
 * <p>Three Win32 windows are created (main, widget and message-only), and a single COM object
 * serves as both the environment and the controller completion handler, the way the upstream
 * webview2_com_handler does. Init work runs from msgWndProc rather than from the COM callbacks
 * themselves, so the nested pump that waits on AddScriptToExecuteOnDocumentCreated has a clean
 * stack to run on.
 */
public final class Win32WebView extends WebviewBase {

  /** The logger of the library. */
  private static final System.Logger log = System.getLogger("io.avaje.webview");

  private static final String EDGE_RELEASE_GUID = "{F3017226-FE2A-4295-8BDF-00C3A9A7E4C5}";
  private static final String EDGE_UPDATE_KEY =
      "SOFTWARE\\Microsoft\\EdgeUpdate\\ClientState\\" + EDGE_RELEASE_GUID;

  /** Downcall handle: create env fn. */
  private static final MethodHandle CREATE_ENV_FN;
  private static final boolean USE_LOADER_DLL;

  static {
    MethodHandle fn = null;
    var loaderDll = false;

    try {
      final var lib = SymbolLookup.libraryLookup("WebView2Loader.dll", Arena.global());
      fn =
          Linker.nativeLinker()
              .downcallHandle(
                  lib.find("CreateCoreWebView2EnvironmentWithOptions").orElseThrow(),
                  FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
      loaderDll = true;
    } catch (final Exception ignored) {
    }

    if (fn == null) {
      final var ebWebViewPath = findEbWebViewFromRegistry();
      if (ebWebViewPath != null) {
        try (var a = Arena.ofConfined()) {
          final var hLib =
              (MemorySegment)
                  Win32.LoadLibraryW.invokeExact(
                      a.allocateFrom(ebWebViewPath, StandardCharsets.UTF_16LE));
          if (hLib.address() != 0) {
            final var fnAddr =
                (MemorySegment)
                    Win32.GetProcAddress.invokeExact(
                        hLib, a.allocateFrom("CreateWebViewEnvironmentWithOptionsInternal"));
            if (fnAddr.address() != 0) {
              fn =
                  Linker.nativeLinker()
                      .downcallHandle(
                          fnAddr,
                          FunctionDescriptor.of(
                              JAVA_INT, JAVA_INT, JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
            }
          }
        } catch (final Throwable ignored) {
        }
      }
    }

    if (fn == null) {
      throw new UnsatisfiedLinkError(
          "WebView2 not available - install Microsoft Edge or the WebView2 Runtime");
    }
    CREATE_ENV_FN = fn;
    USE_LOADER_DLL = loaderDll;
  }

  private static String findEbWebViewFromRegistry() {
    final var osArch = System.getProperty("os.arch", "");
    final var arch =
        "amd64".equals(osArch) || "x86_64".equals(osArch)
            ? "x64"
            : "x86".equals(osArch) || "i386".equals(osArch) ? "x86" : "arm64";
    for (final long root : new long[] {Win32.HKEY_LOCAL_MACHINE, Win32.HKEY_CURRENT_USER}) {
      final var ebWebView = Win32.regQueryString(root, EDGE_UPDATE_KEY, "EBWebView");
      if (ebWebView == null) {
        continue;
      }
      var p = ebWebView;
      if (!p.endsWith("\\") && !p.endsWith("/")) {
        p += "\\";
      }
      return p + "EBWebView\\" + arch + "\\EmbeddedBrowserWebView.dll";
    }
    return null;
  }

  /** JavaScript function the init script uses to post a message to the web message handler. */
  private static final String POST_FN =
      "function(message){return window.chrome.webview.postMessage(message);}";

  /** Set when GTK destroyed the window. */
  private volatile boolean windowDestroyed;

  /** The thread that built this window. Win32 delivers its messages only to that thread. */
  private final Thread uiThread = Thread.currentThread();

  private final Arena arenaStubs = Arena.ofShared();
  private final List<MemorySegment> windowClasses = new ArrayList<>(3);

  private volatile MemorySegment hwnd, hwndMsg, hwndWidget;

  private volatile ComController controller;
  private volatile ComWebView2 webView2;

  /** {@code ICoreWebView2Environment*}, kept (AddRef) for {@code CreateWebResourceResponse}. */
  private volatile MemorySegment environment = MemorySegment.NULL;

  /** The WebView2 user data folder from the builder, {@code null} for the shared default. */
  private final Path dataDirectory;

  /** The handler of the app scheme, {@code null} without one. */
  private volatile WebviewAssetHandler assetHandler;

  /**
   * Tells the init pump in {@link #embedWebView2} to stop. Set by {@code doInitTasks} or by any
   * error path along the way, and volatile because the write comes from the COM callback thread.
   */
  private volatile boolean webviewReady;

  /** Set once {@link #close()} ran. */
  private volatile boolean closed;
  private boolean debugMode;

  private final List<String> scriptIds = new ArrayList<>();
  // Pairs each nativeAddUserScript call with its completion, in submission order.
  private final ConcurrentLinkedQueue<Runnable> scriptDoneCallbacks = new ConcurrentLinkedQueue<>();

  private volatile int minW, minH, maxW, maxH;
  private int parentOffsetX, parentOffsetY;
  private volatile boolean firstNavigationDone;
  private volatile boolean pageLoadedOnce;
  private volatile boolean htmlNavigationStarted;

  /**
   * The address Java asked for last, or {@code null} for HTML. WebView2 can report a completed
   * {@code about:blank} navigation of its own before the first page, which must not count as a page
   * load.
   */
  private volatile String requestedUrl;

  /** The address of the navigation that started last, the fallback when WebView2 gives no source. */
  private volatile String lastStartedUri;
  private volatile boolean fullscreenActive;
  private int savedStyle;
  private final int[] savedRect = new int[4];
  private int currentDpi = Win32.DEFAULT_DPI;

  /**
   * Cross-thread dispatch queue. Anything added here is drained on the UI thread by {@code
   * msgWndProc} on the next {@link Win32#WM_APP}, unless a nested pump is running.
   */
  private final ConcurrentLinkedQueue<Runnable> pending = new ConcurrentLinkedQueue<>();

  /**
   * Re-entrant pump nesting depth, raised to 1 while {@link #nativeAddUserScript} waits for an
   * {@code AddScriptToExecuteOnDocumentCreated} completion. Above zero, {@code msgWndProc} leaves
   * {@link #pending} alone, since such a pump only waits on COM completions, and those
   * arrive over IPC rather than as WM_APP.
   */
  private int nestedPumpDepth = 0;

  // One COM object for both the env and ctrl callbacks, dispatched on ctrlPhase.
  private MemorySegment combinedHandler;

  /**
   * Which phase the combined COM handler is in: {@code false} while the environment completion is
   * outstanding, {@code true} from the {@code CreateCoreWebView2Controller} call onwards.
   */
  private volatile boolean ctrlPhase;

  // WndProc upcall stubs
  /** Upcall stub for the native callback mainWndProcStub. */
  /** Upcall stub for the native callback mainWndProcStub. */
  /** Upcall stub for the native callback mainWndProcStub. */
  private MemorySegment mainWndProcStub, msgWndProcStub, widgetWndProcStub;
  private MemorySegment cachedQI, cachedAddRef, cachedRelease;

  public Win32WebView(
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
    Win32.coInitialize();
    Win32.enablePerMonitorDpiAwareness();
    buildWndProcStubs();
    createWindows();
    if (this.parentWindow.address() != 0) {
      Win32.enableWindow(this.parentWindow, false);
    }
    embedWebView2(debug);
    setSizeImpl(width, height);
    Win32.centerWindow(hwnd, this.parentWindow);
    if (moveParentWithChild && this.parentWindow.address() != 0) {
      try (var a = Arena.ofConfined()) {
        final var cr = a.allocate(Win32.RECT_LAYOUT);
        final var pr = a.allocate(Win32.RECT_LAYOUT);
        final var _ = (int) Win32.GetWindowRect.invokeExact(hwnd, cr);
        final var _ = (int) Win32.GetWindowRect.invokeExact(this.parentWindow, pr);
        parentOffsetX = pr.get(JAVA_INT, 0) - cr.get(JAVA_INT, 0);
        parentOffsetY = pr.get(JAVA_INT, 4) - cr.get(JAVA_INT, 4);
      } catch (final Throwable t) {
        throw new RuntimeException(t);
      }
    }
  }

  @Override
  public void run() {
    pumpLoop(() -> windowDestroyed);
    if (controller != null) {
      closed = true;
      doClose();
    }
    releaseWindowClasses();
    arenaStubs.close();
  }

  // The message-only window has its own parent. Windows can still dispatch queued WM_APP
  // messages to it after the main window and its widget have been destroyed.
  private synchronized void releaseWindowClasses() {
    try {
      if ((int) Win32.DestroyWindow.invokeExact(hwndMsg) == 0) {
        throw new IllegalStateException("DestroyWindow (message) failed");
      }
      hwndMsg = MemorySegment.NULL;
      pending.clear();
      final var hInstance = Win32.getModuleHandle();
      for (final var atom : windowClasses) {
        if ((int) Win32.UnregisterClassW.invokeExact(atom, hInstance) == 0) {
          throw new IllegalStateException("UnregisterClassW failed");
        }
      }
    } catch (final Throwable t) {
      throw new IllegalStateException("Failed to release Win32 window callbacks", t);
    }
  }

  @Override
  public synchronized void close() {
    if (closed) {
      return;
    }
    closed = true;
    dispatchImpl(this::doClose);
  }

  private void doClose() {
    saveWindowState();
    if (!windowDestroyed && hwnd != null && hwnd.address() != 0) {
      try {
        final var _ = (int) Win32.ShowWindow.invokeExact(hwnd, Win32.SW_HIDE);
      } catch (final Throwable ignored) {
      }
    }
    if (controller != null) {
      controller.close();
      controller = null;
    }
    if (webView2 != null) {
      webView2.release();
      webView2 = null;
    }
    assetHandler = null;
    final var env = environment;
    environment = MemorySegment.NULL;
    if (env.address() != 0) {
      Win32.release(env);
    }
    if (!windowDestroyed && hwnd != null && hwnd.address() != 0) {
      try {
        final var _ = (int) Win32.DestroyWindow.invokeExact(hwnd);
      } catch (final Throwable ignored) {
      }
    }
    if (parentWindow.address() != 0) {
      Win32.enableWindow(parentWindow, true);
      Win32.setForegroundWindow(parentWindow);
    }
  }

  @Override
  public MemorySegment nativeWindowPointer() {
    return hwnd != null ? hwnd : MemorySegment.NULL;
  }

  /**
   * Serves the app scheme from the virtual host {@code https://<scheme>.localhost}, see {@link
   * WindowsAssets}. Queued like every other UI task, so it is in place before the first navigation
   * the builder queues after it.
   */
  @Override
  protected void registerAssets(String scheme, WebviewAssetHandler handler) {
    dispatchImpl(
        () -> {
          if (webView2 == null || environment.address() == 0) {
            throw new IllegalStateException("WebView2 is not initialized");
          }
          assetHandler = handler;
          try {
            final var mh =
                MethodHandles.lookup()
                    .findVirtual(
                        Win32WebView.class,
                        "onWebResourceRequested",
                        MethodType.methodType(
                            int.class,
                            MemorySegment.class,
                            MemorySegment.class,
                            MemorySegment.class))
                    .bindTo(this);
            final var hr =
                webView2.addWebResourceRequested(
                    buildComObject(
                        Linker.nativeLinker()
                            .upcallStub(
                                mh,
                                FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
                                arenaStubs)));
            if (hr != 0) {
              throw new IllegalStateException(
                  "add_WebResourceRequested failed: 0x" + Integer.toHexString(hr));
            }
          } catch (final ReflectiveOperationException e) {
            throw new RuntimeException(e);
          }
          final var filterHr =
              webView2.addWebResourceRequestedFilter(
                  "https://" + scheme + ".localhost/*", WindowsAssets.WEB_RESOURCE_CONTEXT_ALL);
          if (filterHr != 0) {
            throw new IllegalStateException(
                "AddWebResourceRequestedFilter failed: 0x" + Integer.toHexString(filterHr));
          }
        });
  }

  /**
   * {@code ICoreWebView2WebResourceRequestedEventHandler::Invoke} for the app scheme.
   *
   * @param self the Objective-C receiver
   */
  @SuppressWarnings("unused")
  public int onWebResourceRequested(MemorySegment self, MemorySegment sender, MemorySegment args) {
    final var handler = assetHandler;
    if (handler != null && !closed) {
      WindowsAssets.respond(environment, args, handler);
    }
    return 0;
  }

  @Override
  protected void navigateImpl(String url) {
    requestedUrl = url;
    htmlNavigationStarted = false;
    webView2.navigate(url);
  }

  @Override
  protected void setZoomImpl(double factor) {
    if (controller != null && !closed) {
      controller.putZoomFactor(factor);
    }
  }

  @Override
  protected void reloadImpl() {
    if (webView2 != null && !closed) {
      htmlNavigationStarted = false;
      webView2.reload();
    }
  }

  @Override
  protected void openDevToolsImpl() {
    if (webView2 != null && !closed) {
      webView2.openDevToolsWindow();
    }
  }

  @Override
  protected String getPageUrlImpl() {
    return currentUrl();
  }

  @Override
  protected void setUserAgentImpl(String userAgent) {
    final var settings = webView2.getSettings();
    if (settings == null) {
      return;
    }
    try {
      settings.putUserAgent(userAgent);
    } finally {
      settings.release();
    }
  }

  @Override
  protected void setBrowserShortcutsImpl(boolean enabled) {
    final var settings = webView2.getSettings();
    if (settings == null) {
      return;
    }
    try {
      settings.putBrowserShortcutsEnabled(enabled);
    } catch (final RuntimeException e) {
      log.log(java.lang.System.Logger.Level.WARNING, "Could not switch the WebView2 shortcuts: " + e.getMessage());
    } finally {
      settings.release();
    }
  }

  /**
   * Tells whether this Windows draws {@code backdrop}, see {@link Webview#isBackdropSupported}.
   *
   * @param backdrop the material
   * @return {@code true} if it is shown
   */
  public static boolean backdropSupported(Backdrop backdrop) {
    return Win32.backdropSupported(backdrop);
  }

  /**
   * Shows the material through DWM and makes the page see-through, so the page does not hide it.
   * Without a material the page gets its white background back, unless the app asked for a
   * transparent window itself.
   */
  @Override
  protected void setBackdropImpl(Backdrop backdrop) {
    if (closed || windowDestroyed || hwnd == null || hwnd.address() == 0) {
      return;
    }
    if (!Win32.applyBackdrop(hwnd, backdrop)) {
      log.log(ERROR, "Windows rejected the backdrop {0}", backdrop);
      return;
    }
    currentBackdrop = backdrop;
    // The frame the backdrop spreads over would show the buttons of the system. Decide on them.
    applySystemButtons();
    if (controller != null) {
      controller.putDefaultBackgroundColor(
          backdrop != Backdrop.NONE || explicitTransparent ? 0 : pageColor());
    }
  }

  /** The color behind the page as {@code 0xAARRGGBB}, opaque: the app's, or white. */
  private int pageColor() {
    return backgroundRgb >= 0 ? 0xFF000000 | backgroundRgb : 0xFFFFFFFF;
  }

  @Override
  protected void setBackgroundColorImpl(int rgb) {
    // WebView2 paints this behind the page; it only honours opaque colors and fully transparent
    if (controller != null && !closed && !explicitTransparent && currentBackdrop == Backdrop.NONE
        && !transparent) {
      controller.putDefaultBackgroundColor(0xFF000000 | rgb);
    }
  }

  @Override
  protected void setContentProtectionImpl(boolean enabled) {
    final int affinity = enabled ? Win32.WDA_EXCLUDEFROMCAPTURE : Win32.WDA_NONE;
    if (!Win32.setWindowDisplayAffinity(hwnd, affinity)) {
      throw new IllegalStateException("SetWindowDisplayAffinity failed");
    }
  }

  @Override
  protected void setTitleImpl(String title) {
    Win32.setWindowText(hwnd, title);
  }

  @Override
  protected void setSizeImpl(int width, int height) {
    try {
      final var frame = Win32.frameSize(hwnd, width, height);
      currentDpi = (int) Win32.GetDpiForWindow.invokeExact(hwnd);
      final var _ =
          (int)
              Win32.SetWindowPos.invokeExact(
                  hwnd,
                  MemorySegment.NULL,
                  0,
                  0,
                  frame[0],
                  frame[1],
                  Win32.SWP_NOZORDER
                      | Win32.SWP_NOACTIVATE
                      | Win32.SWP_NOMOVE
                      | Win32.SWP_FRAMECHANGED);
      correctClientSize(width, height, frame);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Makes the client area exactly the requested size. The frame was calculated for a standard
   * window, but a borderless window has other non-client areas, so the first guess can be off. A
   * wrong size would grow or shrink a remembered window with every start.
   *
   * @param width the requested client width in logical pixels
   * @param height the requested client height in logical pixels
   * @param frame the outer size that was applied as the first guess
   */
  private void correctClientSize(int width, int height, int[] frame) throws Throwable {
    // rounded up, so that converting the real size back to logical pixels gives the request again
    final var wantWidth = (width * currentDpi + Win32.DEFAULT_DPI - 1) / Win32.DEFAULT_DPI;
    final var wantHeight = (height * currentDpi + Win32.DEFAULT_DPI - 1) / Win32.DEFAULT_DPI;
    try (var a = Arena.ofConfined()) {
      final var rect = Win32.getClientRect(hwnd, a);
      final var haveWidth = rect.get(JAVA_INT, 8) - rect.get(JAVA_INT, 0);
      final var haveHeight = rect.get(JAVA_INT, 12) - rect.get(JAVA_INT, 4);
      if (haveWidth == wantWidth && haveHeight == wantHeight) {
        return;
      }
      final var _ =
          (int)
              Win32.SetWindowPos.invokeExact(
                  hwnd,
                  MemorySegment.NULL,
                  0,
                  0,
                  frame[0] + wantWidth - haveWidth,
                  frame[1] + wantHeight - haveHeight,
                  Win32.SWP_NOZORDER | Win32.SWP_NOACTIVATE | Win32.SWP_NOMOVE);
    }
  }

  @Override
  protected void setMinSizeImpl(int width, int height) {
    minW = width;
    minH = height;
  }

  @Override
  protected void setMaxSizeImpl(int width, int height) {
    maxW = width;
    maxH = height;
  }

  @Override
  protected void disableMaximizeImpl() {
    try {
      final var style = (int) Win32.GetWindowLong.invokeExact(hwnd, Win32.GWL_STYLE);
      final var _ =
          (int)
              Win32.SetWindowLong.invokeExact(hwnd, Win32.GWL_STYLE, style & ~Win32.WS_MAXIMIZEBOX);
      final var _ =
          (int)
              Win32.SetWindowPos.invokeExact(
                  hwnd,
                  MemorySegment.NULL,
                  0,
                  0,
                  0,
                  0,
                  Win32.SWP_NOMOVE
                      | Win32.SWP_NOSIZE
                      | Win32.SWP_NOZORDER
                      | Win32.SWP_NOACTIVATE
                      | Win32.SWP_FRAMECHANGED);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  @Override
  protected void setFixedSizeImpl(int width, int height) {
    try {
      final var style = (int) Win32.GetWindowLong.invokeExact(hwnd, Win32.GWL_STYLE);
      final var _ =
          (int)
              Win32.SetWindowLong.invokeExact(
                  hwnd, Win32.GWL_STYLE, style & ~(Win32.WS_THICKFRAME | Win32.WS_MAXIMIZEBOX));
      final var frame = Win32.frameSize(hwnd, width, height);
      final var _ =
          (int)
              Win32.SetWindowPos.invokeExact(
                  hwnd,
                  MemorySegment.NULL,
                  0,
                  0,
                  frame[0],
                  frame[1],
                  Win32.SWP_NOZORDER
                      | Win32.SWP_NOACTIVATE
                      | Win32.SWP_NOMOVE
                      | Win32.SWP_FRAMECHANGED);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  @Override
  protected void setHtmlImpl(String html) {
    requestedUrl = null;
    webView2.navigateToString(html);
  }

  @Override
  protected void evalImpl(String js) {
    if (closed) {
      return;
    }
    webView2.executeScript(js);
  }

  @Override
  protected boolean onUIThread() {
    return Thread.currentThread() == uiThread;
  }

  @Override
  protected synchronized void dispatchImpl(Runnable r) {
    if (windowDestroyed || hwndMsg == null || hwndMsg.address() == 0) {
      return;
    }
    pending.add(r);
    try {
      final var _ = (int) Win32.PostMessageW.invokeExact(hwndMsg, Win32.WM_APP, 0L, 0L);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  @Override
  protected void nativeAddUserScript(String js) {
    final boolean[] done = {false};
    scriptDoneCallbacks.add(() -> done[0] = true);
    final var handler = buildScriptAddedHandler();
    final var hr = webView2.addScriptToExecuteOnDocumentCreated(js, handler);
    if (hr == 0) {
      nestedPumpDepth++;
      try {
        pumpLoop(() -> done[0]);
      } finally {
        nestedPumpDepth--;
        wakeUpAfterNestedPump();
      }
    } else {
      scriptDoneCallbacks.poll();
    }
  }

  /**
   * Tasks that were queued while a nested pump ran were not drained then (see {@link
   * #msgWndProc}), and their wake-up message is gone. Asks for another one, or a task such as the
   * close of the window would wait for a message that never comes.
   */
  private void wakeUpAfterNestedPump() {
    if (nestedPumpDepth != 0 || pending.isEmpty() || windowDestroyed || hwndMsg == null) {
      return;
    }
    try {
      final var _ = (int) Win32.PostMessageW.invokeExact(hwndMsg, Win32.WM_APP, 0L, 0L);
    } catch (final Throwable ignored) {
    }
  }

  @Override
  protected void nativeReplaceUserScripts(List<String> scripts) {
    // Install first, remove after: a page that is created while this runs (each add pumps
    // messages) must never find the bridge or the backdrop script missing.
    final var stale = new ArrayList<>(scriptIds);
    scriptIds.clear();
    for (final String s : scripts) nativeAddUserScript(s);
    for (final String id : stale) webView2.removeScriptToExecuteOnDocumentCreated(id);
  }

  @Override
  protected void nativeRemoveAllUserScripts() {
    for (final String id : scriptIds) webView2.removeScriptToExecuteOnDocumentCreated(id);
    scriptIds.clear();
  }

  /**
   * Whether the system lets the colors and corners of a window be set, Windows 11 and later.
   *
   * @return {@code true} on Windows 11
   */
  public static boolean titleBarStyleSupported() {
    return Win32.buildNumber() >= Win32.BUILD_WINDOWS_11;
  }

  @Override
  protected void showFileDialogImpl(
      DialogMode mode,
      @org.jspecify.annotations.Nullable String title,
      java.nio.file.@org.jspecify.annotations.Nullable Path directory,
      @org.jspecify.annotations.Nullable String suggestedName,
      List<io.avaje.webview.FileFilter> filters,
      java.util.function.Consumer<List<java.nio.file.Path>> done) {
    // The dialog is modal and returns when the user is done.
    done.accept(
        mode == DialogMode.FOLDER
            ? WinFileDialog.folder(hwnd, title, directory)
            : WinFileDialog.files(
                hwnd,
                mode == DialogMode.SAVE,
                mode == DialogMode.OPEN_MANY,
                title,
                directory,
                suggestedName,
                filters));
  }

  /** The material that is shown now, set once Windows took it. */
  private Backdrop currentBackdrop = Backdrop.NONE;

  /** The room of the buttons of the system in pixels, {@code null} while they are not shown. */
  private int @org.jspecify.annotations.Nullable [] controlsSize;

  @Override
  protected void setTitleBarOverlayImpl(boolean overlay) {
    applySystemButtons();
  }

  /**
   * Shows or hides the buttons of the system on a borderless window. The Desktop Window Manager
   * draws them as soon as the frame reaches into the window, which a backdrop does, whether the
   * page has room for them or not. Without the system menu style it does not; with it, and with
   * the area under the buttons taken out of the web view, they work like in any other window.
   */
  private void applySystemButtons() {
    if (!borderless || closed || windowDestroyed || hwnd == null || hwnd.address() == 0) {
      return;
    }
    try {
      final var style = (int) Win32.GetWindowLong.invokeExact(hwnd, Win32.GWL_STYLE);
      final var wanted =
          titleBarOverlay ? style | Win32.WS_SYSMENU : style & ~Win32.WS_SYSMENU;
      if (wanted != style) {
        final var _ = (int) Win32.SetWindowLong.invokeExact(hwnd, Win32.GWL_STYLE, wanted);
        final var _ =
            (int)
                Win32.SetWindowPos.invokeExact(
                    hwnd,
                    MemorySegment.NULL,
                    0,
                    0,
                    0,
                    0,
                    Win32.SWP_NOZORDER
                        | Win32.SWP_NOACTIVATE
                        | Win32.SWP_NOMOVE
                        | Win32.SWP_NOSIZE
                        | Win32.SWP_FRAMECHANGED);
      }
      if (titleBarOverlay && currentBackdrop == Backdrop.NONE) {
        // The buttons are drawn on the frame, so it has to reach into the window
        final var bounds = Win32.captionButtonBounds(hwnd);
        Win32.extendFrameTop(hwnd, bounds != null ? bounds[3] + 1 : 48);
      }
      updateControlsRegion();
    } catch (final Throwable t) {
      log.log(ERROR, "Could not change the buttons of the window", t);
    }
  }

  /**
   * Takes the area of the buttons out of the web view, so the mouse reaches the window and the
   * Desktop Window Manager there, and tells the page how much room it is.
   */
  private void updateControlsRegion() {
    if (hwndWidget == null || hwndWidget.address() == 0) {
      return;
    }
    try (var a = Arena.ofConfined()) {
      final var bounds = borderless && titleBarOverlay ? Win32.captionButtonBounds(hwnd) : null;
      if (bounds == null) {
        final var _ = (int) Win32.SetWindowRgn.invokeExact(hwndWidget, MemorySegment.NULL, 1);
        controlsSize = null;
        publishControlsSize();
        return;
      }
      final var window = a.allocate(Win32.RECT_LAYOUT);
      final var widget = a.allocate(Win32.RECT_LAYOUT);
      final var _ = (int) Win32.GetWindowRect.invokeExact(hwnd, window);
      final var _ = (int) Win32.GetWindowRect.invokeExact(hwndWidget, widget);
      // The bounds are relative to the window, the region to the web view
      final var dx = widget.get(JAVA_INT, 0) - window.get(JAVA_INT, 0);
      final var dy = widget.get(JAVA_INT, 4) - window.get(JAVA_INT, 4);
      final var width = widget.get(JAVA_INT, 8) - widget.get(JAVA_INT, 0);
      final var height = widget.get(JAVA_INT, 12) - widget.get(JAVA_INT, 4);
      final var whole = (MemorySegment) Win32.CreateRectRgn.invokeExact(0, 0, width, height);
      final var hole =
          (MemorySegment)
              Win32.CreateRectRgn.invokeExact(
                  bounds[0] - dx, bounds[1] - dy, bounds[2] - dx, bounds[3] - dy);
      final var _ = (int) Win32.CombineRgn.invokeExact(whole, whole, hole, 4 /* RGN_DIFF */);
      final var _ = (int) Win32.DeleteObject.invokeExact(hole);
      // The window owns the region from here on
      final var _ = (int) Win32.SetWindowRgn.invokeExact(hwndWidget, whole, 1);
      controlsSize = new int[] {bounds[2] - bounds[0], bounds[3] - bounds[1]};
      publishControlsSize();
    } catch (final Throwable t) {
      log.log(ERROR, "Could not make room for the buttons of the window", t);
    }
  }

  /** Puts the room of the buttons into CSS variables on {@code <html>}. */
  private void publishControlsSize() {
    if (closed || webView2 == null) {
      return;
    }
    final var size = controlsSize;
    final var js =
        size == null
            ? "(function(){var s=document.documentElement&&document.documentElement.style;"
                + "if(s){s.removeProperty('--webview-controls-width');"
                + "s.removeProperty('--webview-controls-height');}})()"
            : "(function(){var s=document.documentElement&&document.documentElement.style;"
                + "if(s){s.setProperty('--webview-controls-width','"
                + toLogical(size[0])
                + "px');s.setProperty('--webview-controls-height','"
                + toLogical(size[1])
                + "px');}})()";
    evalImpl(js);
  }

  @Override
  protected void onPageLoadedImpl() {
    if (controlsSize != null) {
      publishControlsSize();
    }
  }

  /**
   * Lets the Desktop Window Manager answer for its buttons.
   *
   * @return the answer, or {@code null} if the message is not for the buttons
   */
  private @org.jspecify.annotations.Nullable Long answerForButtons(
      MemorySegment hWnd, int msg, long wParam, long lParam) {
    try (var a = Arena.ofConfined()) {
      final var result = a.allocate(JAVA_LONG);
      final var handled = (int) Win32.DwmDefWindowProc.invokeExact(hWnd, msg, wParam, lParam, result);
      return handled != 0 ? result.get(JAVA_LONG, 0) : null;
    } catch (final Throwable t) {
      return null;
    }
  }

  @Override
  protected void setTitleBarImpl(io.avaje.webview.TitleBar titleBar) {
    Win32.applyTitleBar(hwnd, titleBar.caption(), titleBar.text(), titleBar.border());
  }

  @Override
  protected void setCornerStyleImpl(io.avaje.webview.CornerStyle cornerStyle) {
    Win32.applyCornerPreference(
        hwnd,
        switch (cornerStyle) {
          case DEFAULT -> 0;
          case SQUARE -> 1;
          case ROUND -> 2;
          case ROUND_SMALL -> 3;
        });
  }

  @Override
  public void setDarkAppearance(boolean dark) {
    dispatchImpl(() -> Win32.applyDarkMode(hwnd, dark));
  }

  @Override
  public Webview maximizeWindow() {
    dispatchImpl(() -> Win32.showWindow(hwnd, Win32.SW_MAXIMIZE));
    return this;
  }

  @Override
  public Webview unmaximizeWindow() {
    dispatchImpl(() -> Win32.showWindow(hwnd, Win32.SW_RESTORE));
    return this;
  }

  @Override
  public boolean isMaximized() {
    return Win32.isZoomed(hwnd);
  }

  @Override
  public Webview fullscreen() {
    dispatchImpl(
        () -> {
          if (!fullscreenActive) {
            // Remember the style and bounds so exitFullscreen() can put them back.
            try (var a = Arena.ofConfined()) {
              savedStyle = (int) Win32.GetWindowLong.invokeExact(hwnd, Win32.GWL_STYLE);
              final var rect = a.allocate(Win32.RECT_LAYOUT);
              final var _ = (int) Win32.GetWindowRect.invokeExact(hwnd, rect);
              for (var i = 0; i < 4; i++) {
                savedRect[i] = rect.get(JAVA_INT, i * 4L);
              }
            } catch (final Throwable t) {
              throw new RuntimeException(t);
            }
          }
          Win32.fullscreen(hwnd);
          fullscreenActive = true;
        });
    return this;
  }

  @Override
  protected void exitFullscreenImpl() {
    if (!fullscreenActive) {
      return;
    }
    fullscreenActive = false;
    try {
      final var _ = (int) Win32.SetWindowLong.invokeExact(hwnd, Win32.GWL_STYLE, savedStyle);
      final var _ =
          (int)
              Win32.SetWindowPos.invokeExact(
                  hwnd,
                  MemorySegment.NULL,
                  savedRect[0],
                  savedRect[1],
                  savedRect[2] - savedRect[0],
                  savedRect[3] - savedRect[1],
                  Win32.SWP_NOZORDER | Win32.SWP_FRAMECHANGED);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  @Override
  protected boolean isFullscreenImpl() {
    return fullscreenActive;
  }

  @Override
  protected void showWindowImpl() {
    if (firstNavigationDone) {
      revealWindow();
    }
  }

  @Override
  protected void hideWindowImpl() {
    if (firstNavigationDone) {
      Win32.showWindow(hwnd, Win32.SW_HIDE);
    }
  }

  @Override
  protected void restoreWindowImpl() {
    if (Win32.isIconic(hwnd)) {
      Win32.showWindow(hwnd, Win32.SW_RESTORE);
    }
  }

  @Override
  protected boolean isMinimizedImpl() {
    return Win32.isIconic(hwnd);
  }

  @Override
  protected void focusWindowImpl() {
    restoreWindowImpl();
    Win32.setForegroundWindow(hwnd);
    focusWebView2();
  }

  @Override
  protected int @org.jspecify.annotations.Nullable [] getPositionImpl() {
    try (var a = Arena.ofConfined()) {
      final var rect = a.allocate(Win32.RECT_LAYOUT);
      final var ok = (int) Win32.GetWindowRect.invokeExact(hwnd, rect);
      return ok == 0 ? null : new int[] {rect.get(JAVA_INT, 0), rect.get(JAVA_INT, 4)};
    } catch (final Throwable t) {
      return null;
    }
  }

  @Override
  protected void setPositionImpl(int x, int y) {
    try {
      final var ok =
          (int)
              Win32.SetWindowPos.invokeExact(
                  hwnd,
                  MemorySegment.NULL,
                  x,
                  y,
                  0,
                  0,
                  Win32.SWP_NOZORDER | Win32.SWP_NOACTIVATE | Win32.SWP_NOSIZE);
      final var now = getPositionImpl();
      if (now == null || now[0] != x || now[1] != y) {
        log.log(
            System.Logger.Level.WARNING,
            "setPosition({0}, {1}): SetWindowPos returned {2}, the window is at {3}, zoomed={4}, iconic={5}",
            x,
            y,
            ok,
            now == null ? "unknown" : now[0] + "," + now[1],
            Win32.isZoomed(hwnd),
            (int) Win32.IsIconic.invokeExact(hwnd) != 0);
      }
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  @Override
  protected void centerImpl() {
    try (var a = Arena.ofConfined()) {
      final var rect = a.allocate(Win32.RECT_LAYOUT);
      final var _ = (int) Win32.GetWindowRect.invokeExact(hwnd, rect);
      final var width = rect.get(JAVA_INT, 8) - rect.get(JAVA_INT, 0);
      final var height = rect.get(JAVA_INT, 12) - rect.get(JAVA_INT, 4);
      // SM_CXSCREEN 0, SM_CYSCREEN 1: the primary screen
      final var screenWidth = (int) Win32.GetSystemMetrics.invokeExact(0);
      final var screenHeight = (int) Win32.GetSystemMetrics.invokeExact(1);
      setPositionImpl(Math.max(0, (screenWidth - width) / 2), Math.max(0, (screenHeight - height) / 2));
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  @Override
  protected void setAlwaysOnTopImpl(boolean alwaysOnTop) {
    try {
      // HWND_TOPMOST is (HWND) -1, HWND_NOTOPMOST (HWND) -2
      final var _ =
          (int)
              Win32.SetWindowPos.invokeExact(
                  hwnd,
                  MemorySegment.ofAddress(alwaysOnTop ? -1L : -2L),
                  0,
                  0,
                  0,
                  0,
                  Win32.SWP_NOMOVE | Win32.SWP_NOSIZE | Win32.SWP_NOACTIVATE);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  @Override
  protected void setResizableImpl(boolean resizable) {
    try {
      final var style = (int) Win32.GetWindowLong.invokeExact(hwnd, Win32.GWL_STYLE);
      final var bits = Win32.WS_THICKFRAME | Win32.WS_MAXIMIZEBOX;
      final var _ =
          (int)
              Win32.SetWindowLong.invokeExact(
                  hwnd, Win32.GWL_STYLE, resizable ? style | bits : style & ~bits);
      final var _ =
          (int)
              Win32.SetWindowPos.invokeExact(
                  hwnd,
                  MemorySegment.NULL,
                  0,
                  0,
                  0,
                  0,
                  Win32.SWP_NOZORDER
                      | Win32.SWP_NOACTIVATE
                      | Win32.SWP_NOMOVE
                      | Win32.SWP_NOSIZE
                      | Win32.SWP_FRAMECHANGED);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  @Override
  protected int @org.jspecify.annotations.Nullable [] getScreenAreaImpl() {
    try {
      // SM_XVIRTUALSCREEN 76, SM_YVIRTUALSCREEN 77, SM_CXVIRTUALSCREEN 78, SM_CYVIRTUALSCREEN 79
      return new int[] {
        (int) Win32.GetSystemMetrics.invokeExact(76),
        (int) Win32.GetSystemMetrics.invokeExact(77),
        (int) Win32.GetSystemMetrics.invokeExact(78),
        (int) Win32.GetSystemMetrics.invokeExact(79)
      };
    } catch (final Throwable t) {
      return null;
    }
  }

  @Override
  protected WindowSize getSizeImpl() {
    try (var a = Arena.ofConfined()) {
      final var rect = Win32.getClientRect(hwnd, a);
      return new WindowSize(
          toLogical(rect.get(JAVA_INT, 8) - rect.get(JAVA_INT, 0)),
          toLogical(rect.get(JAVA_INT, 12) - rect.get(JAVA_INT, 4)));
    }
  }

  @Override
  public Webview minimizeWindow() {
    dispatchImpl(() -> Win32.showWindow(hwnd, Win32.SW_MINIMIZE));
    return this;
  }

  @Override
  public boolean isHidden() {
    return Win32.isHidden(hwnd);
  }

  @Override
  protected void startWindowDragImpl() {
    Win32.startWindowDrag(hwnd);
  }

  @Override
  public void setIcon(Path path) {
    final var name = path.getFileName().toString();
    if (!name.endsWith(".ico")) {
      throw new IllegalStateException("Win32 setIcon requires a .ico file, got: " + name);
    }
    dispatchImpl(() -> Win32.setIcon(hwnd, path));
  }

  /**
   * Creates the upcall stubs for the three WndProc callbacks in {@link #arenaStubs}. Has to run
   * before {@link #createWindows}, which puts them in the {@code lpfnWndProc} field of each {@code
   * WNDCLASSEXW}.
   */
  private void buildWndProcStubs() {
    final var linker = Linker.nativeLinker();
    final var fd = FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG);
    try {
      final var lookup = MethodHandles.lookup();
      mainWndProcStub =
          linker.upcallStub(
              lookup
                  .findVirtual(
                      Win32WebView.class,
                      "mainWndProc",
                      MethodType.methodType(
                          long.class, MemorySegment.class, int.class, long.class, long.class))
                  .bindTo(this),
              fd,
              arenaStubs);
      msgWndProcStub =
          linker.upcallStub(
              lookup
                  .findVirtual(
                      Win32WebView.class,
                      "msgWndProc",
                      MethodType.methodType(
                          long.class, MemorySegment.class, int.class, long.class, long.class))
                  .bindTo(this),
              fd,
              arenaStubs);
      widgetWndProcStub =
          linker.upcallStub(
              lookup
                  .findVirtual(
                      Win32WebView.class,
                      "widgetWndProc",
                      MethodType.methodType(
                          long.class, MemorySegment.class, int.class, long.class, long.class))
                  .bindTo(this),
              fd,
              arenaStubs);
    } catch (final ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  /**
   * WndProc for the main (top-level) window. Handles:
   *
   * <ul>
   *   <li>{@link Win32#WM_DESTROY}: ends the message loop for this window.
   *   <li>{@link Win32#WM_CLOSE}: delegates to {@link #close()}.
   *   <li>{@link Win32#WM_SIZE}: resizes the widget child window to match the new client area.
   *   <li>{@link Win32#WM_ACTIVATE}: moves WebView2 focus to the controller on activation.
   *   <li>{@link Win32#WM_GETMINMAXINFO}: enforces min/max size constraints.
   *   <li>{@link Win32#WM_SETTINGCHANGE}: re-applies dark mode when the system color scheme
   *       changes ({@code ImmersiveColorSet} area).
   * </ul>
   */
  @SuppressWarnings("unused")
  public long mainWndProc(MemorySegment hWnd, int msg, long wParam, long lParam) {
    if (borderless
        && titleBarOverlay
        && (msg == Win32.WM_NCHITTEST
            || msg == Win32.WM_NCMOUSEMOVE
            || msg == Win32.WM_NCLBUTTONDOWN
            || msg == Win32.WM_NCLBUTTONUP
            || msg == Win32.WM_NCMOUSELEAVE)) {
      final var answer = answerForButtons(hWnd, msg, wParam, lParam);
      if (answer != null) {
        return answer;
      }
    }
    switch (msg) {
      case Win32.WM_DESTROY -> {
        windowDestroyed = true;
        return 0;
      }
      case Win32.WM_CLOSE -> { // User close
        if (fireCloseRequested()) {
          close();
        }
        return 0;
      }
      case Win32.WM_SIZE -> {
        resizeWidget(hWnd);
        if (hwnd != null && wParam != Win32.SIZE_MINIMIZED) {
          final var width = (int) (lParam & 0xFFFF);
          final var height = (int) ((lParam >> 16) & 0xFFFF);
          fireResized(toLogical(width), toLogical(height));
        }
        fireWindowStateMaybeChanged();
        return 0;
      }
      case Win32.WM_MOVE -> {
        if (hwnd != null) {
          fireMoved();
        }
        return 0;
      }
      case Win32.WM_ACTIVATE -> {
        final var active = (int) (wParam & 0xFFFF) != Win32.WA_INACTIVE;
        if (active) {
          focusWebView2();
        }
        fireFocusChanged(active);
        return 0;
      }
      case Win32.WM_GETMINMAXINFO -> {
        applyMinMaxInfo(lParam);
        return 0;
      }
      case Win32.WM_SETTINGCHANGE -> {
        if (lParam != 0) {
          try {
            final var area =
                MemorySegment.ofAddress(lParam)
                    .reinterpret(256 * 2)
                    .getString(0, StandardCharsets.UTF_16LE);
            if ("ImmersiveColorSet".equals(area)) {
              Win32.applyDarkMode(hWnd, isDarkTheme());
            }
          } catch (final Exception ignored) {
          }
        }
        return 0;
      }
      case Win32.WM_MOVING -> {
        if (moveParentWithChild && parentWindow.address() != 0) {
          final var r = MemorySegment.ofAddress(lParam).reinterpret(16);
          final int newLeft = r.get(JAVA_INT, 0);
          final int newTop = r.get(JAVA_INT, 4);
          try {
            final var _ =
                (int)
                    Win32.SetWindowPos.invokeExact(
                        parentWindow,
                        MemorySegment.NULL,
                        newLeft + parentOffsetX,
                        newTop + parentOffsetY,
                        0,
                        0,
                        Win32.SWP_NOSIZE | Win32.SWP_NOZORDER | Win32.SWP_NOACTIVATE);
          } catch (final Throwable ignored) {
          }
        }
      }
      case Win32.WM_NCCALCSIZE -> {
        if (borderless && wParam == 1) {
          MemorySegment rect = MemorySegment.ofAddress(lParam).reinterpret(48);
          int left = rect.get(JAVA_INT, 0);
          int top = rect.get(JAVA_INT, 4);
          boolean zoomed = Win32.isZoomed(hwnd);
          if (outline || zoomed) {
            try {
              long _ = (long) Win32.DefWindowProcW.invokeExact(hwnd, msg, wParam, lParam);
            } catch (Throwable _) {
            }
            int frame = rect.get(JAVA_INT, 0) - left;
            rect.set(JAVA_INT, 4, zoomed ? top + frame : top);
          }
          return 0;
        }
      }
      case Win32.WM_DPICHANGED -> {
        // lParam already holds the rect scaled for the new DPI.
        final var suggested = MemorySegment.ofAddress(lParam).reinterpret(16);
        final var left = suggested.get(JAVA_INT, 0);
        final var top = suggested.get(JAVA_INT, 4);
        final var right = suggested.get(JAVA_INT, 8);
        final var bottom = suggested.get(JAVA_INT, 12);
        try {
          final var _ =
              (int)
                  Win32.SetWindowPos.invokeExact(
                      hWnd,
                      MemorySegment.NULL,
                      left,
                      top,
                      right - left,
                      bottom - top,
                      Win32.SWP_NOACTIVATE | Win32.SWP_NOZORDER);
        } catch (final Throwable t) {
          throw new RuntimeException(t);
        }
        currentDpi = (int) (wParam >>> 16);
        return 0;
      }
    }
    try {
      return (long) Win32.DefWindowProcW.invokeExact(hWnd, msg, wParam, lParam);
    } catch (final Throwable t) {
      return 0;
    }
  }

  /**
   * WndProc for the message-only window ({@code HWND_MESSAGE} parent). Handles {@link Win32#WM_APP}
   * by draining the {@link #pending} queue on the UI thread.
   *
   * <p>Inside {@link #nativeAddUserScript}'s nested pump ({@link #nestedPumpDepth} above zero)
   * pending tasks are deliberately left alone; that pump is only waiting on COM completions, which
   * come over WebView2's IPC.
   */
  @SuppressWarnings("unused")
  public long msgWndProc(MemorySegment hWnd, int msg, long wParam, long lParam) {
    if (msg == Win32.WM_APP) {
      // Tasks stay queued through a nested pump and get picked up once the outer pump sees a
      // WM_APP at depth 0.
      if (nestedPumpDepth == 0) {
        Runnable r;
        while (!windowDestroyed && (r = pending.poll()) != null) {
          // An exception escaping an upcall terminates the JVM, so a failing task only gets logged.
          try {
            r.run();
          } catch (final Throwable t) {
            System.getLogger("io.avaje.webview")
                .log(System.Logger.Level.ERROR, "UI task failed", t);
          }
        }
      }
      return 0;
    }
    try {
      return (long) Win32.DefWindowProcW.invokeExact(hWnd, msg, wParam, lParam);
    } catch (final Throwable t) {
      return 0;
    }
  }

  /**
   * WndProc for the WebView2 widget (child) window. Handles {@link Win32#WM_SIZE} by updating the
   * WebView2 controller bounds to fill the new client area.
   */
  @SuppressWarnings("unused")
  public long widgetWndProc(MemorySegment hWnd, int msg, long wParam, long lParam) {
    if (msg == Win32.WM_SIZE) {
      resizeWebView2(hWnd);
      return 0;
    }
    try {
      return (long) Win32.DefWindowProcW.invokeExact(hWnd, msg, wParam, lParam);
    } catch (final Throwable t) {
      return 0;
    }
  }

  /**
   * Creates the three Win32 windows required by the WebView2 embedding model:
   *
   * <ol>
   *   <li>Main window: top-level, visible, owns the title bar and chrome.
   *   <li>Widget window: {@code WS_CHILD} of main; hosts the WebView2 controller.
   *   <li>Message-only window: {@code HWND_MESSAGE} parent; receives {@link Win32#WM_APP} for
   *       cross-thread dispatch.
   * </ol>
   *
   * Each window registers its own class, named with {@link System#identityHashCode} so several
   * windows can exist at once.
   */
  private void createWindows() {
    try (var a = Arena.ofConfined()) {
      final var hInstance = Win32.getModuleHandle();

      final var mainCls = "AvajeWebView_" + System.identityHashCode(this);
      registerClass(a, hInstance, mainCls, mainWndProcStub);
      hwnd =
          (MemorySegment)
              Win32.CreateWindowExW.invokeExact(
                  transparent ? Win32.WS_EX_NOREDIRECTBITMAP : 0,
                  a.allocateFrom(mainCls, StandardCharsets.UTF_16LE),
                  a.allocateFrom("", StandardCharsets.UTF_16LE),
                  Win32.WS_OVERLAPPEDWINDOW,
                  Win32.CW_USEDEFAULT,
                  Win32.CW_USEDEFAULT,
                  0,
                  0,
                  parentWindow,
                  MemorySegment.NULL,
                  hInstance,
                  MemorySegment.NULL);
      if (hwnd == null || hwnd.address() == 0) {
        throw new RuntimeException("CreateWindowExW (main) failed");
      }

      final var widgetCls = "AvajeWebView_Widget_" + System.identityHashCode(this);
      registerClass(a, hInstance, widgetCls, widgetWndProcStub);
      hwndWidget =
          (MemorySegment)
              Win32.CreateWindowExW.invokeExact(
                  transparent
                      ? (0x10000 | Win32.WS_EX_NOREDIRECTBITMAP) /* WS_EX_CONTROLPARENT */
                      : 0x10000 /* WS_EX_CONTROLPARENT */,
                  a.allocateFrom(widgetCls, StandardCharsets.UTF_16LE),
                  MemorySegment.NULL,
                  Win32.WS_CHILD,
                  0,
                  0,
                  0,
                  0,
                  hwnd,
                  MemorySegment.NULL,
                  hInstance,
                  MemorySegment.NULL);
      if (hwndWidget == null || hwndWidget.address() == 0) {
        throw new RuntimeException("CreateWindowExW (widget) failed");
      }

      final var msgCls = "AvajeWebView_Msg_" + System.identityHashCode(this);
      registerClass(a, hInstance, msgCls, msgWndProcStub);
      hwndMsg =
          (MemorySegment)
              Win32.CreateWindowExW.invokeExact(
                  0,
                  a.allocateFrom(msgCls, StandardCharsets.UTF_16LE),
                  MemorySegment.NULL,
                  0,
                  0,
                  0,
                  0,
                  0,
                  MemorySegment.ofAddress(-3L) /* HWND_MESSAGE */,
                  MemorySegment.NULL,
                  hInstance,
                  MemorySegment.NULL);
      if (hwndMsg == null || hwndMsg.address() == 0) {
        throw new RuntimeException("CreateWindowExW (message) failed");
      }

    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Registers a Win32 window class with the given WndProc stub. The 80-byte {@code WNDCLASSEXW}
   * is filled by offset rather than through a named layout, since it is written once and never
   * read back.
   *
   * @param a the arena that owns the native allocations
   */
  private void registerClass(
      Arena a, MemorySegment hInstance, String cls, MemorySegment proc) {
    final var wce = a.allocate(80);
    wce.set(JAVA_INT, 0, 80);
    wce.set(JAVA_INT, 4, 0x0003); // CS_HREDRAW | CS_VREDRAW
    wce.set(ADDRESS, 8, proc);
    wce.set(JAVA_INT, 16, 0);
    wce.set(JAVA_INT, 20, 0);
    wce.set(ADDRESS, 24, hInstance);
    wce.set(ADDRESS, 32, MemorySegment.NULL);
    wce.set(ADDRESS, 40, MemorySegment.NULL);
    wce.set(ADDRESS, 48, MemorySegment.NULL);
    wce.set(ADDRESS, 56, MemorySegment.NULL);
    wce.set(ADDRESS, 64, a.allocateFrom(cls, StandardCharsets.UTF_16LE));
    wce.set(ADDRESS, 72, MemorySegment.NULL);
    try {
      final var atom = (short) Win32.RegisterClassExW.invokeExact(wce);
      if (atom == 0) {
        throw new IllegalStateException("RegisterClassExW failed for " + cls);
      }
      windowClasses.add(MemorySegment.ofAddress(Short.toUnsignedLong(atom)));
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  private void embedWebView2(boolean debug) {
    debugMode = debug;
    combinedHandler = buildCombinedHandler();
    try {
      String userData;
      if (dataDirectory != null) {
        java.nio.file.Files.createDirectories(dataDirectory);
        userData = dataDirectory.toString();
      } else {
        userData = System.getenv("APPDATA");
        if (userData == null) {
          userData = System.getProperty("user.home");
        }
        userData += "\\avaje-webview";
      }
      int hr;
      if (USE_LOADER_DLL) {
        try (var a = Arena.ofConfined()) {
          hr =
              (int)
                  CREATE_ENV_FN.invokeExact(
                      MemorySegment.NULL,
                      a.allocateFrom(userData, StandardCharsets.UTF_16LE),
                      MemorySegment.NULL,
                      combinedHandler);
        }
      } else {
        try (var a = Arena.ofConfined()) {
          hr =
              (int)
                  CREATE_ENV_FN.invokeExact(
                      1 /* isBuiltin */,
                      0 /* installed */,
                      a.allocateFrom(userData, StandardCharsets.UTF_16LE),
                      MemorySegment.NULL,
                      combinedHandler);
        }
      }
      if (hr != 0) {
        throw new RuntimeException(
            "CreateCoreWebView2Environment failed: 0x" + Integer.toHexString(hr));
      }
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }

    // Runs until the deferred init task in msgWndProc has done settings, scripts and show. That
    // task calls nativeAddUserScript, which needs a running pump underneath it to receive the
    // AddScriptToExecuteOnDocumentCreated completions.
    pumpLoop(() -> webviewReady);
    if (webView2 == null) {
      throw new RuntimeException("WebView2 initialization failed");
    }
  }

  private MemorySegment buildCombinedHandler() {
    try {
      final var mh =
          MethodHandles.lookup()
              .findVirtual(
                  Win32WebView.class,
                  "onCombinedInvoke",
                  MethodType.methodType(
                      int.class, MemorySegment.class, int.class, MemorySegment.class))
              .bindTo(this);
      return buildComObject(
          Linker.nativeLinker()
              .upcallStub(
                  mh, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS), arenaStubs));
    } catch (final ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  /**
   * Called by WebView2 for both CreateCoreWebView2EnvironmentCompletedHandler::Invoke and
   * CreateCoreWebView2ControllerCompletedHandler::Invoke, split apart on {@link #ctrlPhase}.
   *
   * @param self the Objective-C receiver
   */
  @SuppressWarnings("unused")
  public int onCombinedInvoke(MemorySegment self, int hr, MemorySegment ptr) {
    if (!ctrlPhase) {
      return onEnvCompleted(hr, ptr);
    }
    return onCtrlCompleted(hr, ptr);
  }

  private int onEnvCompleted(int hr, MemorySegment env) {
    if (hr != 0) {
      webviewReady = true;
      return hr;
    }
    // Kept for CreateWebResourceResponse; WebView2 drops its own reference after this callback.
    nativeAddRef(env);
    environment = env;
    // The same object serves as the ctrl handler: QI hands back self for whatever interface
    // WebView2 asks about, including ICoreWebView2CreateCoreWebView2ControllerCompletedHandler.
    ctrlPhase = true;
    final var createCtrl = Win32.vtableFn(env, 3);
    try {
      final var mh =
          Linker.nativeLinker()
              .downcallHandle(
                  createCtrl, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
      final var createHr = (int) mh.invokeExact(env, hwndWidget, combinedHandler);
      if (createHr != 0) {
        webviewReady = true;
      }
    } catch (final Throwable t) {
      webviewReady = true;
      throw new RuntimeException(t);
    }
    return 0;
  }

  private int onCtrlCompleted(int hr, MemorySegment ctrlPtr) {
    if (hr != 0) {
      webviewReady = true;
      return hr;
    }

    // WebView2 drops its reference when this callback returns, which frees the controller and
    // leaves every later call failing with 0x8007139f.
    nativeAddRef(ctrlPtr);

    controller = new ComController(ctrlPtr);
    final var wv2Ptr = controller.getCoreWebView2();
    if (wv2Ptr.address() == 0 || (wv2Ptr.address() & 7) != 0) {
      webviewReady = true;
      return -1;
    }
    webView2 = new ComWebView2(wv2Ptr);

    // Safe to do from inside the controller callback, these are local COM calls with no IPC.
    addWebMessageHandler();
    addPermissionHandler();
    registerDownloadHandler();
    addProcessFailedHandler();
    addNavigationStartingHandler();
    addNewWindowHandler();

    // Settings, scripts, resize and show all need IPC, so they wait for msgWndProc to run them
    // on a stack that isn't inside a WebView2 callback.
    pending.add(this::doInitTasks);
    try {
      final var _ = (int) Win32.PostMessageW.invokeExact(hwndMsg, Win32.WM_APP, 0L, 0L);
    } catch (final Throwable ignored) {
    }

    return 0;
  }

  /** Runs from msgWndProc, under the init pump, once the controller callback has returned. */
  private void doInitTasks() {
    applySettings(debugMode);
    Win32.applyDarkMode(hwnd, isDarkTheme());
    if (transparent) {
      applyTransparency();
    } else if (backgroundRgb >= 0) {
      controller.putDefaultBackgroundColor(pageColor());
    }
    setupJsBridge(POST_FN); // nativeAddUserScript nests a pump, which is fine from msgWndProc
    resizeWidget(hwnd);
    try {
      final var _ = controller.putIsVisible(true);
      final var _ = (int) Win32.ShowWindow.invokeExact(hwndWidget, Win32.SW_SHOW);
      final var _ = (int) Win32.UpdateWindow.invokeExact(hwndWidget);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
    addNavigationCompletedHandler();
    webviewReady = true; // lets the embedWebView2 pump exit
  }

  private void addNavigationCompletedHandler() {
    try {
      final var mh =
          MethodHandles.lookup()
              .findVirtual(
                  Win32WebView.class,
                  "onNavigationCompleted",
                  MethodType.methodType(
                      int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      final var _ =
          webView2.addNavigationCompleted(
              buildComObject(
                  Linker.nativeLinker()
                      .upcallStub(
                          mh,
                          FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
                          arenaStubs)));
    } catch (final ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  @SuppressWarnings("unused")
  public int onNavigationCompleted(MemorySegment self, MemorySegment sender, MemorySegment args) {
    if (!firstNavigationDone) {
      firstNavigationDone = true;
      if (visibleRequested) {
        revealWindow();
      }
    }
    try {
      // ICoreWebView2NavigationCompletedEventArgs: vtable[3] get_IsSuccess. A cancelled or failed
      // navigation also completes, but loads no page.
      try (var a = Arena.ofConfined()) {
        final var success = a.allocate(JAVA_INT);
        final var getIsSuccess =
            Linker.nativeLinker()
                .downcallHandle(
                    Win32.vtableFn(args, 3), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        final var _ = (int) getIsSuccess.invokeExact(args, success);
        if (success.get(JAVA_INT, 0) == 0) {
          // vtable[4] get_WebErrorStatus; 14 is OPERATION_CANCELED, which a veto or a newer
          // navigation causes and which is no failure
          final var status = a.allocate(JAVA_INT);
          final var getStatus =
              Linker.nativeLinker()
                  .downcallHandle(
                      Win32.vtableFn(args, 4), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
          final var _ = (int) getStatus.invokeExact(args, status);
          if (status.get(JAVA_INT, 0) != 14) {
            final var uri = lastStartedUri;
            fireLoadFailed(
                uri != null ? uri : "", status.get(JAVA_INT, 0), webErrorName(status.get(JAVA_INT, 0)));
          }
          return 0;
        }
      }
      final var source = currentUrl();
      // The page that was handed over as a string completes as about:blank too, but it did start
      // as a data: address, which the initial blank page of WebView2 never does. And once a page
      // has loaded, a blank one is a navigation of the page itself, not the initial page.
      final var html = htmlNavigationStarted;
      if ("about:blank".equals(source)
          && !"about:blank".equals(requestedUrl)
          && !html
          && !pageLoadedOnce) {
        return 0; // the initial blank page of WebView2, not something the app loaded
      }
      pageLoadedOnce = true;
      firePageLoaded(source);
    } catch (final Throwable t) {
      log.log(ERROR, "NavigationCompleted handler failed", t);
    }
    return 0;
  }

  private void addNavigationStartingHandler() {
    try {
      final var mh =
          MethodHandles.lookup()
              .findVirtual(
                  Win32WebView.class,
                  "onNavigationStarting",
                  MethodType.methodType(
                      int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      final var handler =
          buildComObject(
              Linker.nativeLinker()
                  .upcallStub(
                      mh, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS), arenaStubs));
      webView2.addNavigationStarting(handler);
      webView2.addFrameNavigationStarting(handler);
    } catch (final ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  /**
   * Handles both NavigationStarting (main frame) and FrameNavigationStarting (iframes), which share
   * one event argument type. A blocked navigation is cancelled through {@code put_Cancel}.
   *
   * @param self the Objective-C receiver
   */
  @SuppressWarnings("unused")
  public int onNavigationStarting(MemorySegment self, MemorySegment sender, MemorySegment args) {
    try {
      // ICoreWebView2NavigationStartingEventArgs: vtable[3] get_Uri, vtable[8] put_Cancel
      final var uri = argsUri(args);
      lastStartedUri = uri;
      if (uri != null && uri.startsWith("data:")) {
        htmlNavigationStarted = true;
      }
      if (!fireNavigationRequested(uri)) {
        final var putCancel =
            Linker.nativeLinker()
                .downcallHandle(
                    Win32.vtableFn(args, 8), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
        final var _ = (int) putCancel.invokeExact(args, 1);
      }
    } catch (final Throwable t) {
      log.log(ERROR, "NavigationStarting handler failed", t);
    }
    return 0;
  }

  private void addNewWindowHandler() {
    try {
      final var mh =
          MethodHandles.lookup()
              .findVirtual(
                  Win32WebView.class,
                  "onNewWindowRequested",
                  MethodType.methodType(
                      int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      webView2.addNewWindowRequested(
          buildComObject(
              Linker.nativeLinker()
                  .upcallStub(
                      mh, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS), arenaStubs)));
    } catch (final ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  /**
   * Marks every new window request handled without supplying a window, which makes WebView2 skip
   * its own popup, then hands the URL to {@code onNewWindow}.
   *
   * @param self the Objective-C receiver
   */
  @SuppressWarnings("unused")
  public int onNewWindowRequested(MemorySegment self, MemorySegment sender, MemorySegment args) {
    try {
      // ICoreWebView2NewWindowRequestedEventArgs: vtable[3] get_Uri, vtable[6] put_Handled
      final var url = argsUri(args);
      final var putHandled =
          Linker.nativeLinker()
              .downcallHandle(
                  Win32.vtableFn(args, 6), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
      final var _ = (int) putHandled.invokeExact(args, 1);
      fireNewWindowRequested(url);
    } catch (final Throwable t) {
      log.log(ERROR, "NewWindowRequested handler failed", t);
    }
    return 0;
  }

  /** Reads {@code get_Uri}, vtable index 3 on both navigation event argument interfaces. */
  private static String argsUri(MemorySegment args) throws Throwable {
    try (var a = Arena.ofConfined()) {
      final var pUri = a.allocate(ADDRESS);
      final var getUri =
          Linker.nativeLinker()
              .downcallHandle(
                  Win32.vtableFn(args, 3), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      final var hr = (int) getUri.invokeExact(args, pUri);
      return Win32.takeComString(hr, pUri.get(ADDRESS, 0));
    }
  }

  /**
   * Opens {@code uri} with its registered application through {@code ShellExecuteW}.
   *
   * @param uri a {@code file:} URI or a resource URI
   */
  public static void openExternal(String uri) {
    Win32.shellOpen(uri);
  }

  /**
   * Returns the address of the current page. {@code get_Source} can come back empty, for example
   * for a {@code data:} page right after it loaded, so the address of the navigation Java asked for
   * or that started last stands in.
   */
  private String currentUrl() {
    final var source = webView2.getSource();
    if (!source.isEmpty()) {
      return source;
    }
    final var requested = requestedUrl;
    if (requested != null) {
      return requested;
    }
    final var started = lastStartedUri;
    return started == null ? "" : started;
  }

  private void revealWindow() {
    try {
      final var _ = (int) Win32.ShowWindow.invokeExact(hwnd, Win32.SW_SHOW);
      final var _ = (int) Win32.UpdateWindow.invokeExact(hwnd);
      final var _ = (MemorySegment) Win32.SetFocus.invokeExact(hwnd);
    } catch (final Throwable _) {
    }
    focusWebView2();
    // The size was set while the window was hidden, before any listener could exist, and showing
    // it sends no WM_SIZE. Report it now; fireResized skips a size it has already reported.
    final var size = getSizeImpl();
    fireResized(size.width(), size.height());
  }

  /** Converts physical pixels at the window's current DPI into logical (96 DPI) pixels. */
  private int toLogical(int physical) {
    return physical * Win32.DEFAULT_DPI / windowDpi();
  }

  private int windowDpi() {
    try {
      final var dpi = (int) Win32.GetDpiForWindow.invokeExact(hwnd);
      return dpi > 0 ? dpi : Win32.DEFAULT_DPI;
    } catch (final Throwable t) {
      return Win32.DEFAULT_DPI;
    }
  }

  /// WebMessage handler (JS -> Java)
  private void addWebMessageHandler() {
    try {
      final var mh =
          MethodHandles.lookup()
              .findVirtual(
                  Win32WebView.class,
                  "onWebMessage",
                  MethodType.methodType(
                      int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      webView2.addWebMessageReceived(
          buildComObject(
              Linker.nativeLinker()
                  .upcallStub(
                      mh, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS), arenaStubs)));
    } catch (final ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  @SuppressWarnings("unused")
  public int onWebMessage(MemorySegment self, MemorySegment sender, MemorySegment args) {
    // vtable[5] is ICoreWebView2WebMessageReceivedEventArgs::TryGetWebMessageAsString
    try (var a = Arena.ofConfined()) {
      final var pStr = a.allocate(ADDRESS);
      final var tryGet =
          Linker.nativeLinker()
              .downcallHandle(
                  Win32.vtableFn(args, 5), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      final var hr = (int) tryGet.invokeExact(args, pStr);
      if (hr == 0) {
        final var strPtr = pStr.get(ADDRESS, 0);
        if (strPtr.address() != 0) {
          final var json = strPtr.reinterpret(65536).getString(0, StandardCharsets.UTF_16LE);
          Win32.coTaskMemFree(strPtr);
          if (json.contains("\"__avaje_wv_drop__\"")) {
            handleFileDrop(args, json);
          } else {
            onMessage(json);
          }
        }
      }
    } catch (final Throwable ignored) {
    }
    return 0;
  }

  /** Asks an object for another interface of it; {@code NULL} when it has none. */
  private static MemorySegment queryInterface(Arena a, MemorySegment obj, String iid)
      throws Throwable {
    final var out = a.allocate(ADDRESS);
    final var qi =
        Linker.nativeLinker()
            .downcallHandle(
                Win32.vtableFn(obj, 0), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
    final var hr = (int) qi.invokeExact(obj, Win32.guid(a, iid), out);
    return hr == 0 ? out.get(ADDRESS, 0) : MemorySegment.NULL;
  }

  /**
   * The page posted the files of a drop as additional objects of a web message, the only way
   * WebView2 gives out their paths. {@code ICoreWebView2WebMessageReceivedEventArgs2} has {@code
   * get_AdditionalObjects} at slot 3; the collection has {@code get_Count} at 3 and {@code
   * GetValueAtIndex} at 4; each {@code ICoreWebView2File} has {@code get_Path} at 3.
   */
  private void handleFileDrop(MemorySegment args, String json) {
    try (var a = Arena.ofConfined()) {
      final var args2 = queryInterface(a, args, "06fc7ab7-c90c-4297-9389-33ca01cf6d5e");
      if (args2.address() == 0) {
        log.log(ERROR, "The WebView2 runtime does not hand out the paths of dropped files");
        return;
      }
      final var paths = new java.util.ArrayList<java.nio.file.Path>();
      final var linker = Linker.nativeLinker();
      final var pCollection = a.allocate(ADDRESS);
      final var getObjects =
          linker.downcallHandle(
              Win32.vtableFn(args2, 3), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      if ((int) getObjects.invokeExact(args2, pCollection) == 0) {
        final var collection = pCollection.get(ADDRESS, 0);
        final var pCount = a.allocate(JAVA_INT);
        final var getCount =
            linker.downcallHandle(
                Win32.vtableFn(collection, 3), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        final var _ = (int) getCount.invokeExact(collection, pCount);
        final var getValue =
            linker.downcallHandle(
                Win32.vtableFn(collection, 4),
                FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS));
        for (int i = 0; i < pCount.get(JAVA_INT, 0); i++) {
          final var pValue = a.allocate(ADDRESS);
          if ((int) getValue.invokeExact(collection, i, pValue) != 0) {
            continue;
          }
          final var value = pValue.get(ADDRESS, 0);
          final var file = queryInterface(a, value, "f2c19559-6bc1-4583-a757-90021be9afec");
          if (file.address() != 0) {
            final var pPath = a.allocate(ADDRESS);
            final var getPath =
                linker.downcallHandle(
                    Win32.vtableFn(file, 3), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
            if ((int) getPath.invokeExact(file, pPath) == 0 && pPath.get(ADDRESS, 0).address() != 0) {
              final var text = pPath.get(ADDRESS, 0);
              paths.add(
                  java.nio.file.Path.of(
                      text.reinterpret(65536).getString(0, StandardCharsets.UTF_16LE)));
              Win32.coTaskMemFree(text);
            }
            Win32.release(file);
          }
          Win32.release(value);
        }
        Win32.release(collection);
      }
      Win32.release(args2);
      if (!paths.isEmpty()) {
        fireFileDrop(paths, jsonInt(json, "x"), jsonInt(json, "y"));
      }
    } catch (final Throwable t) {
      log.log(ERROR, "Reading the dropped files failed", t);
    }
  }

  /** The number that follows {@code "name":} in a flat JSON object, or 0. */
  private static int jsonInt(String json, String name) {
    final var m = java.util.regex.Pattern.compile("\"" + name + "\"\\s*:\\s*(-?\\d+)").matcher(json);
    return m.find() ? Integer.parseInt(m.group(1)) : 0;
  }

  private void addPermissionHandler() {
    try {
      final var mh =
          MethodHandles.lookup()
              .findVirtual(
                  Win32WebView.class,
                  "onPermissionRequested",
                  MethodType.methodType(
                      int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      webView2.addPermissionRequested(
          buildComObject(
              Linker.nativeLinker()
                  .upcallStub(
                      mh, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS), arenaStubs)));
    } catch (final ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  @SuppressWarnings("unused")
  public int onPermissionRequested(MemorySegment self, MemorySegment sender, MemorySegment args) {
    try (var a = Arena.ofConfined()) {
      final var pKind = a.allocate(JAVA_INT);
      final var getKind =
          Linker.nativeLinker()
              .downcallHandle(
                  Win32.vtableFn(args, 4), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      final var _ = (int) getKind.invokeExact(args, pKind);
      if (permissionHandler != null) {
        // ICoreWebView2PermissionRequestedEventArgs: get_Uri at 3, put_State at 7
        final var pUri = a.allocate(ADDRESS);
        final var getUri =
            Linker.nativeLinker()
                .downcallHandle(
                    Win32.vtableFn(args, 3), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        final var hr = (int) getUri.invokeExact(args, pUri);
        final var origin = Win32.takeComString(hr, pUri.get(ADDRESS, 0));
        final var permission =
            switch (pKind.get(JAVA_INT, 0)) {
              case 1 -> Permission.MICROPHONE;
              case 2 -> Permission.CAMERA;
              case 3 -> Permission.GEOLOCATION;
              case 4 -> Permission.NOTIFICATIONS;
              case Win32.COREWEBVIEW2_PERMISSION_KIND_CLIPBOARD_READ -> Permission.CLIPBOARD_READ;
              default -> Permission.OTHER;
            };
        final var decision = decidePermission(origin, permission);
        if (decision != PermissionDecision.DEFAULT) {
          // WebView2 saves the state in the profile by default and then stops asking for this
          // origin; the app decides each time, so the answer must not stick.
          // ICoreWebView2PermissionRequestedEventArgs3: put_SavesInProfile at slot 12.
          final var args3 = queryInterface(a, args, "e61670bc-3dce-4177-86d2-c629ae3cb6ac");
          if (args3.address() != 0) {
            final var putSaves =
                Linker.nativeLinker()
                    .downcallHandle(
                        Win32.vtableFn(args3, 12), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
            final var _ = (int) putSaves.invokeExact(args3, 0);
            final var release =
                Linker.nativeLinker()
                    .downcallHandle(Win32.vtableFn(args3, 2), FunctionDescriptor.of(JAVA_INT, ADDRESS));
            final var _ = (int) release.invokeExact(args3);
          }
          final var putState =
              Linker.nativeLinker()
                  .downcallHandle(
                      Win32.vtableFn(args, 7), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
          // COREWEBVIEW2_PERMISSION_STATE: 1 allow, 2 deny
          final var _ = (int) putState.invokeExact(args, decision == PermissionDecision.ALLOW ? 1 : 2);
          return 0;
        }
      }
      // Without a handler of the app, reading the clipboard is allowed without asking, as on Linux
      // (javascript-can-access-clipboard is on).
      if (permissionHandler == null
          && pKind.get(JAVA_INT, 0) == Win32.COREWEBVIEW2_PERMISSION_KIND_CLIPBOARD_READ) {
        final var putState =
            Linker.nativeLinker()
                .downcallHandle(
                    Win32.vtableFn(args, 7), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
        final var _ = (int) putState.invokeExact(args, Win32.COREWEBVIEW2_PERMISSION_STATE_ALLOW);
      }
    } catch (final Throwable ignored) {
    }
    return 0;
  }

  private boolean downloadRegistered;

  @Override
  protected void downloadHandlerChanged() {
    dispatchImpl(this::registerDownloadHandler);
  }

  /**
   * Listens for downloads, once and only when the app has a handler. {@code
   * ICoreWebView2_4::add_DownloadStarting} is slot 75 and the interface is asked for by {@code
   * QueryInterface}.
   */
  private void registerDownloadHandler() {
    if (downloadRegistered || downloadHandler == null || webView2 == null) {
      return;
    }
    downloadRegistered = true;
    try (var a = Arena.ofConfined()) {
      final var wv4 = queryInterface(a, webView2.raw(), "20d02d59-6df2-42dc-bd06-f98a694b1302");
      if (wv4.address() == 0) {
        return;
      }
      final var mh =
          MethodHandles.lookup()
              .findVirtual(
                  Win32WebView.class,
                  "onDownloadStarting",
                  MethodType.methodType(
                      int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      final var handler =
          buildComObject(
              Linker.nativeLinker()
                  .upcallStub(
                      mh, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS), arenaStubs));
      final var add =
          Linker.nativeLinker()
              .downcallHandle(
                  Win32.vtableFn(wv4, 75),
                  FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS));
      final var _ = (int) add.invokeExact(wv4, handler, a.allocate(JAVA_LONG));
    } catch (final Throwable t) {
      log.log(ERROR, "could not listen for downloads", t);
    }
  }

  /**
   * {@code ICoreWebView2DownloadStartingEventArgs}: {@code get_DownloadOperation} 3, {@code
   * put_Cancel} 5, {@code get_ResultFilePath} 6, {@code put_ResultFilePath} 7; the operation has
   * {@code get_Uri} 9 and {@code get_MimeType} 11.
   */
  @SuppressWarnings("unused")
  public int onDownloadStarting(MemorySegment self, MemorySegment sender, MemorySegment args) {
    try (var a = Arena.ofConfined()) {
      if (downloadHandler == null) {
        return 0;
      }
      final var pOp = a.allocate(ADDRESS);
      final var getOp =
          Linker.nativeLinker()
              .downcallHandle(
                  Win32.vtableFn(args, 3), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      final var _ = (int) getOp.invokeExact(args, pOp);
      final var op = pOp.get(ADDRESS, 0);
      final var uri = comString(a, op, 9);
      final var mime = comString(a, op, 11);
      final var path = comString(a, args, 6);
      final var slash = Math.max(path.lastIndexOf('\\'), path.lastIndexOf('/'));
      final var name = slash >= 0 ? path.substring(slash + 1) : path;
      final var decision = decideDownload(new DownloadRequest(uri, name, mime));
      switch (decision.action()) {
        case CANCEL -> {
          final var putCancel =
              Linker.nativeLinker()
                  .downcallHandle(
                      Win32.vtableFn(args, 5), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
          final var _ = (int) putCancel.invokeExact(args, 1);
        }
        case SAVE -> {
          final var target = decision.path().toAbsolutePath();
          if (target.getParent() != null) {
            java.nio.file.Files.createDirectories(target.getParent());
          }
          java.nio.file.Files.deleteIfExists(target);
          final var putPath =
              Linker.nativeLinker()
                  .downcallHandle(
                      Win32.vtableFn(args, 7), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
          final var _ =
              (int)
                  putPath.invokeExact(
                      args, a.allocateFrom(target.toString(), StandardCharsets.UTF_16LE));
        }
        default -> {}
      }
    } catch (final Throwable t) {
      log.log(ERROR, "download decision failed", t);
    }
    return 0;
  }

  /** Reads a {@code LPWSTR} getter at the given slot of a COM object. */
  private static String comString(Arena a, MemorySegment obj, int slot) throws Throwable {
    final var out = a.allocate(ADDRESS);
    final var get =
        Linker.nativeLinker()
            .downcallHandle(
                Win32.vtableFn(obj, slot), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    final var hr = (int) get.invokeExact(obj, out);
    return Win32.takeComString(hr, out.get(ADDRESS, 0));
  }

  private void addProcessFailedHandler() {
    try {
      final var mh =
          MethodHandles.lookup()
              .findVirtual(
                  Win32WebView.class,
                  "onProcessFailed",
                  MethodType.methodType(
                      int.class, MemorySegment.class, MemorySegment.class, MemorySegment.class))
              .bindTo(this);
      webView2.addProcessFailed(
          buildComObject(
              Linker.nativeLinker()
                  .upcallStub(
                      mh, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS), arenaStubs)));
    } catch (final ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  /** The name of a {@code COREWEBVIEW2_WEB_ERROR_STATUS}. */
  private static String webErrorName(int status) {
    return switch (status) {
      case 1 -> "certificate common name is incorrect";
      case 2 -> "certificate expired";
      case 3 -> "client certificate contains errors";
      case 4 -> "certificate revoked";
      case 5 -> "certificate is invalid";
      case 6 -> "server unreachable";
      case 7 -> "timeout";
      case 8 -> "invalid server response";
      case 9 -> "connection aborted";
      case 10 -> "connection reset";
      case 11 -> "disconnected";
      case 12 -> "cannot connect";
      case 13 -> "host name not resolved";
      case 15 -> "redirect failed";
      case 16 -> "unexpected error";
      case 17 -> "authentication required";
      case 18 -> "proxy authentication required";
      default -> "unknown error " + status;
    };
  }

  @SuppressWarnings("unused")
  public int onProcessFailed(MemorySegment self, MemorySegment sender, MemorySegment args) {
    try (var a = Arena.ofConfined()) {
      // ICoreWebView2ProcessFailedEventArgs vtable[3] get_ProcessFailedKind
      final var kind = a.allocate(JAVA_INT);
      final var getKind =
          Linker.nativeLinker()
              .downcallHandle(
                  Win32.vtableFn(args, 3), FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      final var _ = (int) getKind.invokeExact(args, kind);
      fireCrashed(
          switch (kind.get(JAVA_INT, 0)) {
            case 0 -> "browser process exited";
            case 1 -> "render process exited";
            case 2 -> "render process unresponsive";
            case 3 -> "frame render process exited";
            case 4 -> "utility process exited";
            case 5 -> "sandbox helper process exited";
            case 6 -> "gpu process exited";
            default -> "process failed";
          });
    } catch (final Throwable t) {
      log.log(ERROR, "ProcessFailed handler failed", t);
    }
    return 0;
  }

  private MemorySegment buildScriptAddedHandler() {
    try {
      final var mh =
          MethodHandles.lookup()
              .findVirtual(
                  Win32WebView.class,
                  "onScriptAdded",
                  MethodType.methodType(
                      int.class, MemorySegment.class, int.class, MemorySegment.class))
              .bindTo(this);
      return buildComObject(
          Linker.nativeLinker()
              .upcallStub(
                  mh, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS), arenaStubs));
    } catch (final ReflectiveOperationException e) {
      throw new RuntimeException(e);
    }
  }

  @SuppressWarnings("unused")
  public int onScriptAdded(MemorySegment self, int hr, MemorySegment idStr) {
    if (hr == 0 && idStr.address() != 0) {
      try {
        // idStr is an [in] LPCWSTR WebView2 owns, valid only for this callback.
        final var id = idStr.reinterpret(1024).getString(0, StandardCharsets.UTF_16LE);
        scriptIds.add(id);
      } catch (final Exception ignored) {
      }
    }
    // Unblocks the nativeAddUserScript that submitted this script, in submission order.
    final var cb = scriptDoneCallbacks.poll();
    if (cb != null) {
      cb.run();
    }
    return 0;
  }

  private void applySettings(boolean debug) {
    try (var settings = webView2.getSettings()) {
      if (settings != null) {
        settings.putIsStatusBarEnabled(false);
        settings.putAreDevToolsEnabled(debug);
      }
    }
  }

  private void applyTransparency() {
    controller.putDefaultBackgroundColor(0);
  }

  private void resizeWidget(MemorySegment hWnd) {
    if (hwndWidget == null || hwndWidget.address() == 0) {
      return;
    }
    try (var a = Arena.ofConfined()) {
      final var rect = Win32.getClientRect(hWnd, a);
      final var left = rect.get(JAVA_INT, 0);
      final var top = rect.get(JAVA_INT, 4);
      final var right = rect.get(JAVA_INT, 8);
      final var bottom = rect.get(JAVA_INT, 12);
      final var _ =
          (int) Win32.MoveWindow.invokeExact(hwndWidget, left, top, right - left, bottom - top, 1);
    } catch (final Throwable ignored) {
    }
    if (titleBarOverlay) {
      updateControlsRegion();
    }
  }

  private void resizeWebView2(MemorySegment hWnd) {
    if (controller == null) {
      return;
    }
    try (var a = Arena.ofConfined()) {
      final var rect = Win32.getClientRect(hWnd, a);
      final int l = rect.get(JAVA_INT, 0),
          t = rect.get(JAVA_INT, 4),
          r = rect.get(JAVA_INT, 8),
          b = rect.get(JAVA_INT, 12);
      if (r - l <= 0 || b - t <= 0) {
        return;
      }
      controller.putBounds(rect);
    }
  }

  private void focusWebView2() {
    if (controller != null) {
      controller.moveFocus(Win32.COREWEBVIEW2_MOVE_FOCUS_PROGRAMMATIC);
    }
  }

  private void applyMinMaxInfo(long lParam) {
    final var mmi = MemorySegment.ofAddress(lParam).reinterpret(40);
    if (maxW > 0 && maxH > 0) {
      mmi.set(JAVA_INT, Win32.MINMAX_ptMaxSize_x, maxW);
      mmi.set(JAVA_INT, Win32.MINMAX_ptMaxSize_y, maxH);
      mmi.set(JAVA_INT, Win32.MINMAX_ptMaxTrack_x, maxW);
      mmi.set(JAVA_INT, Win32.MINMAX_ptMaxTrack_y, maxH);
    }
    if (minW > 0 && minH > 0) {
      mmi.set(JAVA_INT, Win32.MINMAX_ptMinTrack_x, minW);
      mmi.set(JAVA_INT, Win32.MINMAX_ptMinTrack_y, minH);
    }
  }

  private static boolean isDarkTheme() {
    final var val =
        Win32.regQueryDword(
            Win32.HKEY_CURRENT_USER,
            "SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize",
            "AppsUseLightTheme");
    return val == 0;
  }

  /// Message loop
  private void pumpLoop(BooleanSupplier done) {
    try (var a = Arena.ofConfined()) {
      final var msg = a.allocate(Win32.MSG_LAYOUT);
      for (; ; ) {
        if (done.getAsBoolean()) {
          break;
        }
        final var r = (int) Win32.GetMessageW.invokeExact(msg, MemorySegment.NULL, 0, 0);
        if (r <= 0 || msg.get(JAVA_INT, 8) == Win32.WM_QUIT) {
          if (nestedPumpDepth > 0) {
            // The quit is meant for the outer loop, which would wait for it forever
            Win32.postQuitMessage(0);
          }
          break;
        }
        final var _ = (int) Win32.TranslateMessage.invokeExact(msg);
        final var _ = (long) Win32.DispatchMessageW.invokeExact(msg);
        if (done.getAsBoolean()) {
          break;
        }
      }
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Builds a minimal COM object in {@link #arenaStubs} over a 4-slot vtable: {@code
   * QueryInterface}, {@code AddRef}, {@code Release}, then the given {@code Invoke} stub.
   *
   * <p>That covers {@code IUnknown} plus any of the single-method handler interfaces WebView2 calls
   * into, such as {@code ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler}.
   */
  private MemorySegment buildComObject(MemorySegment invokeStub) {
    final var vtable = arenaStubs.allocate(ADDRESS, 4);
    vtable.setAtIndex(ADDRESS, 0, qiStub());
    vtable.setAtIndex(ADDRESS, 1, addRefStub());
    vtable.setAtIndex(ADDRESS, 2, releaseStub());
    vtable.setAtIndex(ADDRESS, 3, invokeStub);
    final var obj = arenaStubs.allocate(ADDRESS);
    obj.set(ADDRESS, 0, vtable);
    return obj;
  }

  /** Upcall stub for the native callback qiStub. */
  private MemorySegment qiStub() {
    if (cachedQI == null) {
      try {
        cachedQI =
            Linker.nativeLinker()
                .upcallStub(
                    MethodHandles.lookup()
                        .findStatic(
                            Win32WebView.class,
                            "comQI",
                            MethodType.methodType(
                                int.class,
                                MemorySegment.class,
                                MemorySegment.class,
                                MemorySegment.class)),
                    FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS),
                    arenaStubs);
      } catch (final ReflectiveOperationException e) {
        throw new RuntimeException(e);
      }
    }
    return cachedQI;
  }

  /** Upcall stub for the native callback addRefStub. */
  private MemorySegment addRefStub() {
    if (cachedAddRef == null) {
      try {
        cachedAddRef =
            Linker.nativeLinker()
                .upcallStub(
                    MethodHandles.lookup()
                        .findStatic(
                            Win32WebView.class,
                            "comAddRef",
                            MethodType.methodType(long.class, MemorySegment.class)),
                    FunctionDescriptor.of(JAVA_LONG, ADDRESS),
                    arenaStubs);
      } catch (final ReflectiveOperationException e) {
        throw new RuntimeException(e);
      }
    }
    return cachedAddRef;
  }

  /** Upcall stub for the native callback releaseStub. */
  private MemorySegment releaseStub() {
    if (cachedRelease == null) {
      try {
        cachedRelease =
            Linker.nativeLinker()
                .upcallStub(
                    MethodHandles.lookup()
                        .findStatic(
                            Win32WebView.class,
                            "comRelease",
                            MethodType.methodType(long.class, MemorySegment.class)),
                    FunctionDescriptor.of(JAVA_LONG, ADDRESS),
                    arenaStubs);
      } catch (final ReflectiveOperationException e) {
        throw new RuntimeException(e);
      }
    }
    return cachedRelease;
  }

  /**
   * {@code IUnknown::QueryInterface}, returning the object itself whatever is asked for. WebView2
   * only ever queries interfaces this handler is meant to implement. Lifetime comes from {@link
   * #arenaStubs}, not from COM reference counting.
   *
   * @param self the Objective-C receiver
   */
  @SuppressWarnings("unused")
  private static int comQI(MemorySegment self, MemorySegment iid, MemorySegment ppv) {
    if (ppv.address() != 0) {
      ppv.reinterpret(ADDRESS.byteSize()).set(ADDRESS, 0, self);
    }
    return 0; // S_OK
  }

  /**
   * {@code IUnknown::AddRef}. No count kept, {@link #arenaStubs} owns the lifetime.
   *
   * @param self the Objective-C receiver
   */
  @SuppressWarnings("unused")
  private static long comAddRef(MemorySegment self) {
    return 1;
  }

  /**
   * {@code IUnknown::Release}. No count kept, {@link #arenaStubs} owns the lifetime.
   *
   * @param self the Objective-C receiver
   */
  @SuppressWarnings("unused")
  private static long comRelease(MemorySegment self) {
    return 1;
  }

  /// Calls IUnknown::AddRef on a native COM object to keep it alive past the current callback.
  private static void nativeAddRef(MemorySegment comObj) {
    try {
      final var addRef =
          Linker.nativeLinker()
              .downcallHandle(
                  Win32.vtableFn(comObj, 1), // IUnknown::AddRef
                  FunctionDescriptor.of(JAVA_INT, ADDRESS));
      final var _ = (int) addRef.invokeExact(comObj);
    } catch (final Throwable ignored) {
    }
  }
}
