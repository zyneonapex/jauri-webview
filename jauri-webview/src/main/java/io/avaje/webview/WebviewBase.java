package io.avaje.webview;

import static java.lang.System.Logger.Level.DEBUG;
import static java.lang.System.Logger.Level.ERROR;
import static java.lang.System.Logger.Level.INFO;
import static java.lang.System.Logger.Level.TRACE;
import static java.lang.System.Logger.Level.WARNING;

import module java.base;

import module org.jspecify;

import io.avaje.webview.linux.GtkWebView;
import io.avaje.webview.macos.CocoaWebView;
import io.avaje.webview.windows.Win32WebView;

/**
 * Base for the platform-specific {@link Webview} implementations, which are left with the native
 * layer only. The JS bridge, bindings, user-script tracking, console redirect and dispatch routing
 * all live here.
 */
public abstract sealed class WebviewBase implements Webview
    permits GtkWebView, CocoaWebView, Win32WebView {

  @FunctionalInterface
  interface BindCallback {
    void onCall(String id, String req);
  }

  /** The logger of the library. */
  private static final System.Logger log = System.getLogger("io.avaje.webview");

  /** Script that forwards {@code console.*} to the Java logger. */
  private static final String CONSOLE_REDIRECT_JS =
      """
      (function() {
        const original = { ...console };
        function log(name, ...parameters) {
          __$io_avaje_webview$log__(name, ...parameters);
          original[name](...parameters);
        }
        for (const [name, it] of Object.entries(console)) {
          if (typeof it !== "function") {
            continue;
          }
          console[name] = (...parameters) => log(name, ...parameters);
        }
        window.addEventListener("error", event => {
          console.error(event.error);
          return false;
        });
        window.addEventListener("unhandledrejection", event => {
          console.error(event.reason);
          return false;
        });
      })();
      """;

  /**
   * Script that turns marked elements into a title bar: they move the window, a double click
   * toggles maximize, and {@code window.jauri.window} gives the page the window buttons.
   *
   * <p>A region is marked the way Electron ({@code -webkit-app-region: drag}), Tauri ({@code
   * data-tauri-drag-region}) or this library ({@code data-jauri-drag-region} or {@code
   * data-webview-drag}) does it; {@code no-drag} or {@code data-webview-no-drag} cuts a hole into
   * it, for the buttons of a title bar. {@code __DRAG_MODE__} is replaced by the {@link
   * DragRegionMode}.
   */
  private static final String APP_REGION_DRAG_JS =
      """
      (function() {
        'use strict';
        function marked(el, name) {
          return el.hasAttribute(name) && el.getAttribute(name) !== 'false';
        }
        var mode = '__DRAG_MODE__';
        var controls = 'button, a[href], input, select, textarea, label, summary, '
            + '[role="button"], [contenteditable=""], [contenteditable="true"]';
        function region(target) {
          var el = target;
          while (el instanceof HTMLElement) {
            var r = window.getComputedStyle(el).getPropertyValue('-webkit-app-region');
            if (r === 'no-drag' || marked(el, 'data-webview-no-drag')) {
              return null;
            }
            if (mode === 'INHERIT_EXCEPT_CONTROLS' && r !== 'drag' && el.matches(controls)) {
              return null;
            }
            if (r === 'drag') {
              return el;
            }
            if ((marked(el, 'data-jauri-drag-region') || marked(el, 'data-webview-drag')
                || marked(el, 'data-tauri-drag-region')) && (mode !== 'STRICT' || el === target)) {
              return el;
            }
            el = el.parentElement;
          }
          return null;
        }
        function call(action) {
          return window.__avaje_wv_window__(action);
        }
        window.jauri = window.jauri || {};
        window.jauri.window = {
          minimize: function() { return call('minimize'); },
          maximize: function() { return call('maximize'); },
          unmaximize: function() { return call('unmaximize'); },
          toggleMaximize: function() { return call('toggleMaximize'); },
          isMaximized: function() { return call('isMaximized'); },
          close: function() { return call('close'); },
          startDrag: function() { return call('startDrag'); },
          state: function() { return call('state'); },
          onStateChange: function(fn) { return listen('state', fn); },
          onMaximizeChange: function(fn) { return listen('maximized', fn); },
          __state__: function(state, maximized) { publish(state, maximized); }
        };
        var listeners = [];
        var current = { state: 'normal', maximized: false };
        function listen(kind, fn) {
          var entry = { kind: kind, fn: fn };
          listeners.push(entry);
          return function() {
            var i = listeners.indexOf(entry);
            if (i >= 0) { listeners.splice(i, 1); }
          };
        }
        function show() {
          var html = document.documentElement;
          if (html) {
            html.setAttribute('data-window-state', current.state);
            html.setAttribute('data-window-maximized', String(current.maximized));
          }
        }
        function publish(state, maximized) {
          var stateChanged = state !== current.state;
          var maximizedChanged = maximized !== current.maximized;
          current = { state: state, maximized: maximized };
          show();
          listeners.slice().forEach(function(l) {
            try {
              if (l.kind === 'state' && stateChanged) { l.fn(state); }
              if (l.kind === 'maximized' && maximizedChanged) { l.fn(maximized); }
            } catch (e) { console.error(e); }
          });
        }
        function start() {
          show();
          call('state').then(function(s) {
            call('isMaximized').then(function(m) {
              publish(String(s), m === true || m === 'true');
            });
          });
        }
        if (document.documentElement) { start(); }
        else { document.addEventListener('DOMContentLoaded', start); }
        document.addEventListener('mousedown', function(e) {
          if (e.button !== 0 || e.detail > 1 || !region(e.target)) {
            return;
          }
          e.preventDefault();
          __avaje_wv_drag__();
        });
        document.addEventListener('dblclick', function(e) {
          if (e.button === 0 && region(e.target)) {
            e.preventDefault();
            call('toggleMaximize');
          }
        });
      })();
      """;

  /** Reserved message method that carries an {@link #evalResult} result back to Java. */
  private static final String EVAL_RESULT = "__avaje_wv_eval__";

  /**
   * Runs one {@link #evalResult} expression. {@code %1$s} is the quoted request id, {@code %2$s} the
   * expression, placed on its own lines so a trailing line comment can't swallow the closing paren.
   * Marks {@code lastEval} first so {@link #EVALUATE_PARSE_CHECK_JS} can tell it ran.
   */
  private static final String EVALUATE_JS =
      """
      (function() {
        var webview = window.__webview__;
        var id = %1$s;
        webview.lastEval = id;
        function reply(status, value) {
          var message;
          try {
            message = JSON.stringify({
              id: id,
              method: "__avaje_wv_eval__",
              params: [status, value === undefined ? null : value]
            });
          } catch (e) {
            message = JSON.stringify({ id: id, method: "__avaje_wv_eval__", params: [1, String(e)] });
          }
          webview.post(message);
        }
        (async () => (
      %2$s
        ))().then(
          function(value) {
            reply(0, value);
          },
          function(error) {
            reply(1, error instanceof Error ? error.name + ": " + error.message : String(error));
          });
      })();
      """;

  /**
   * Evaluated straight after {@link #EVALUATE_JS}. A syntax error stops that script before it marks
   * {@code lastEval}, and nothing else would ever settle the future, so report the failure here.
   */
  private static final String EVALUATE_PARSE_CHECK_JS =
      """
      (function() {
        var webview = window.__webview__;
        if (webview && webview.lastEval !== %1$s) {
          webview.post(JSON.stringify({
            id: %1$s,
            method: "__avaje_wv_eval__",
            params: [1, "SyntaxError: expression could not be parsed"]
          }));
        }
      })();
      """;

  /** Whether the JavaScript console is forwarded to the Java logger. */
  private final boolean redirectConsole;
  /** Whether the title bar is removed. */
  protected final boolean borderless;
  /** Whether a borderless window keeps its native outline. */
  protected final boolean outline;
  /**
   * Whether the window background is see-through, because the app asked for it or because a
   * backdrop needs it.
   */
  protected final boolean transparent;
  /** Whether the app itself asked for a transparent window, set by the builder. */
  protected volatile boolean explicitTransparent;
  /** The native parent window, or NULL. */
  protected final MemorySegment parentWindow;
  /** Whether the parent follows the child while it is dragged. */
  protected final boolean moveParentWithChild;

  /**
   * Collects the shared options; the platform classes create the native window.
   *
   * @param redirectConsole whether the JavaScript console is forwarded to the Java logger
   * @param borderless whether the title bar is removed
   * @param outline whether a borderless window keeps its native border and shadow
   * @param transparent whether the window background is see-through
   * @param parentWindow the native parent window, or NULL
   * @param moveParentWithChild whether the parent follows when the child is dragged
   */
  protected WebviewBase(
      boolean redirectConsole,
      boolean borderless,
      boolean outline,
      boolean transparent,
      MemorySegment parentWindow,
      boolean moveParentWithChild) {
    this.redirectConsole = redirectConsole;
    this.borderless = borderless;
    this.outline = outline;
    this.transparent = transparent;
    this.parentWindow = parentWindow != null ? parentWindow : MemorySegment.NULL;
    this.moveParentWithChild = moveParentWithChild;
  }

  // JS bridge state. userScripts and bindScriptIdx are only ever touched on the main thread.
  /** User scripts that run at document start, in order. */
  private final List<String> userScripts = new ArrayList<>();
  /** Index of the user script that declares the bindings, {@code -1} before the first one. */
  private int bindScriptIdx = -1;
  /** The registered bindings by name. */
  private final Map<String, BindCallback> bindings = new ConcurrentHashMap<>();
  private final Map<String, CompletableFuture<String>> evaluations = new ConcurrentHashMap<>();

  /** Whether the window should be on screen. */
  protected volatile boolean visibleRequested = true;

  private final List<BooleanSupplier> closeRequestedListeners = new CopyOnWriteArrayList<>();
  private final List<Consumer<WindowSize>> resizeListeners = new CopyOnWriteArrayList<>();
  private final List<Consumer<Boolean>> focusListeners = new CopyOnWriteArrayList<>();
  private final List<Consumer<LoadFailure>> loadFailedListeners = new CopyOnWriteArrayList<>();
  private final List<Consumer<String>> crashedListeners = new CopyOnWriteArrayList<>();
  private final List<Consumer<WindowPosition>> moveListeners = new CopyOnWriteArrayList<>();
  private @Nullable WindowPosition lastPosition;
  private final List<Consumer<WindowState>> windowStateListeners = new CopyOnWriteArrayList<>();
  private final List<Consumer<Boolean>> maximizedListeners = new CopyOnWriteArrayList<>();
  private WindowState lastWindowState = WindowState.NORMAL;
  private boolean lastMaximized;
  private final List<Consumer<Boolean>> themeListeners = new CopyOnWriteArrayList<>();
  /** The system theme as the page last reported it, {@code null} before the first report. */
  private Boolean systemDark;
  /** Whether the window follows the system theme, set by the builder. */
  protected volatile boolean followSystemTheme;
  private final List<Consumer<String>> pageLoadedListeners = new CopyOnWriteArrayList<>();
  private final List<Predicate<String>> navigationChecks = new CopyOnWriteArrayList<>();
  private final List<Consumer<String>> newWindowListeners = new CopyOnWriteArrayList<>();

  private boolean javaNavigationPending;

  // Last values handed to listeners.
  private WindowSize lastSize;
  private Boolean lastFocused;
  private final AtomicLong evaluationIds = new AtomicLong();

  /** {@code true} if the builder enabled the developer tools, set right after construction. */
  volatile boolean developerTools;

  /**
   * Injects the JS bridge init script and sets up console redirection. Call once the user-content
   * manager is configured.
   *
   * @param postFn JS expression that posts messages to Java, e.g. {@code "function(msg){return
   *     window.webkit.messageHandlers.__webview__.postMessage(msg);}"}.
   */
  protected final void setupJsBridge(String postFn) {
    addUserScriptInternal(buildInitScript(postFn));
    bindScriptIdx = userScripts.size();
    final var emptyBind = buildBindScript();
    userScripts.add(emptyBind);
    nativeAddUserScript(emptyBind);
    if (redirectConsole) {
      redirectConsole();
    }
    setupSystemTheme();
    setupFileDrop();
    if (borderless) {
      setupAppRegionDrag();
    }
  }

  /**
   * Script for dropped files. Without it a file dropped on the page replaces the page with the
   * file. {@code __BLOCK__} says whether the app wants that. The listeners of the page run first;
   * only a drop that nobody handled is stopped. {@code window.__jauri_file_drop__} is set when
   * the app listens with {@link #onFileDrop}; then the page tells the native side what was
   * dropped, which is the only way to get the paths (WebView2: additional objects of a web
   * message).
   */
  private static final String FILE_DROP_JS =
      """
      (function() {
        'use strict';
        var block = __BLOCK__;
        function hasFiles(e) {
          var types = e.dataTransfer && e.dataTransfer.types;
          if (!types) { return false; }
          for (var i = 0; i < types.length; i++) {
            if (types[i] === 'Files') { return true; }
          }
          return false;
        }
        window.addEventListener('dragover', function(e) {
          if (!hasFiles(e) || e.defaultPrevented) { return; }
          if (window.__jauri_file_drop__) {
            e.preventDefault();
            e.dataTransfer.dropEffect = 'copy';
          } else if (block) {
            e.preventDefault();
            e.dataTransfer.dropEffect = 'none';
          }
        }, false);
        window.addEventListener('drop', function(e) {
          if (!hasFiles(e)) { return; }
          var wv = window.chrome && window.chrome.webview;
          if (window.__jauri_file_drop__ && wv && typeof wv.postMessageWithAdditionalObjects === 'function') {
            wv.postMessageWithAdditionalObjects(
                JSON.stringify({ method: '__avaje_wv_drop__', x: Math.round(e.clientX), y: Math.round(e.clientY) }),
                Array.prototype.slice.call(e.dataTransfer.files));
          }
          if (block && !e.defaultPrevented) { e.preventDefault(); }
        }, false);
      })();
      """;

  /** Stops the context menu that nobody handled; the page's own listeners run first. */
  private static final String CONTEXT_MENU_JS =
      """
      window.addEventListener('contextmenu', function(e) {
        if (window.__jauri_context_menu__ === false && !e.defaultPrevented) {
          e.preventDefault();
        }
      }, false);
      """;

  /** Stops the keys and the wheel zoom of a browser; the page's own listeners still run. */
  private static final String BROWSER_SHORTCUTS_JS =
      """
      window.addEventListener('keydown', function(e) {
        if (window.__jauri_shortcuts__ !== false || e.isComposing || e.getModifierState('AltGraph')) {
          return;
        }
        var key = (e.key || '').toLowerCase();
        var command = e.ctrlKey || e.metaKey;
        var browserKey = ['f3', 'f5', 'f7', 'f12', 'browserrefresh'].indexOf(key) >= 0;
        var pageCommand = command && !e.altKey && ['r', 'f', 'p', '+', '=', '-', '0'].indexOf(key) >= 0;
        var keypadZoom = command && !e.altKey
            && ['NumpadAdd', 'NumpadSubtract', 'Numpad0'].indexOf(e.code) >= 0;
        var inspect = ((e.ctrlKey && e.shiftKey && !e.altKey) || (e.metaKey && e.altKey))
            && ['i', 'j', 'c'].indexOf(key) >= 0;
        if (browserKey || pageCommand || keypadZoom || inspect
            || (e.metaKey && e.altKey && key === 'r')) {
          e.preventDefault();
        }
      }, true);
      window.addEventListener('wheel', function(e) {
        if (window.__jauri_shortcuts__ === false && (e.ctrlKey || e.metaKey)) {
          e.preventDefault();
        }
      }, {capture: true, passive: false});
      """;

  private volatile boolean contextMenuEnabled = true;
  private volatile boolean browserShortcutsEnabled = true;

  /** Decides permissions of the page, set by the builder. */
  protected volatile @Nullable PermissionHandler permissionHandler;
  /** Decides downloads, set by the builder. */
  protected volatile @Nullable DownloadHandler downloadHandler;

  /** Called after the builder has set {@link #downloadHandler}; platforms hook up what they need. */
  protected void downloadHandlerChanged() {}

  /** Asks the app what a page may do; {@link PermissionDecision#DEFAULT} when it has no say. */
  protected final PermissionDecision decidePermission(String origin, Permission permission) {
    final var handler = permissionHandler;
    if (handler == null) {
      return PermissionDecision.DEFAULT;
    }
    try {
      final var decision = handler.decide(origin, permission);
      return decision == null ? PermissionDecision.DEFAULT : decision;
    } catch (final Throwable t) {
      log.log(ERROR, "onPermission failed, the web view decides", t);
      return PermissionDecision.DEFAULT;
    }
  }

  /** Asks the app what to do with a download; the default when it has no say. */
  protected final DownloadDecision decideDownload(DownloadRequest request) {
    final var handler = downloadHandler;
    if (handler == null) {
      return DownloadDecision.defaultBehavior();
    }
    try {
      final var decision = handler.decide(request);
      return decision == null ? DownloadDecision.defaultBehavior() : decision;
    } catch (final Throwable t) {
      log.log(ERROR, "onDownload failed, the web view decides", t);
      return DownloadDecision.defaultBehavior();
    }
  }

  @Override
  public void setContextMenuEnabled(boolean enabled) {
    contextMenuEnabled = enabled;
    final var script = "window.__jauri_context_menu__ = " + enabled + ";";
    setInitScript(script);
    eval(script);
  }

  @Override
  public void setBrowserShortcutsEnabled(boolean enabled) {
    browserShortcutsEnabled = enabled;
    final var script = "window.__jauri_shortcuts__ = " + enabled + ";";
    setInitScript(script);
    eval(script);
    dispatchImpl(() -> setBrowserShortcutsImpl(enabled));
  }

  /**
   * Switches the shortcuts of the web view itself, where the platform has them. Runs on the UI
   * thread; the key filter of the page is set by {@link #setBrowserShortcutsEnabled(boolean)}.
   *
   * @param enabled {@code false} to turn them off
   */
  protected void setBrowserShortcutsImpl(boolean enabled) {}

  private volatile double zoomFactor = 1.0;

  @Override
  public void setZoom(double factor) {
    if (!(factor > 0)) {
      throw new IllegalArgumentException("The zoom must be above zero: " + factor);
    }
    zoomFactor = factor;
    dispatchImpl(() -> setZoomImpl(factor));
  }

  @Override
  public double getZoom() {
    return zoomFactor;
  }

  /** Zooms the page, on the UI thread. */
  protected void setZoomImpl(double factor) {}

  private static final String CLEAR_SITE_DATA_JS =
      """
      (async function() {
        try { localStorage.clear(); } catch (e) {}
        try { sessionStorage.clear(); } catch (e) {}
        try {
          document.cookie.split(';').forEach(function(c) {
            var name = c.split('=')[0].trim();
            if (name) { document.cookie = name + '=;expires=Thu, 01 Jan 1970 00:00:00 GMT;path=/'; }
          });
        } catch (e) {}
        try { if (window.caches) { for (const k of await caches.keys()) { await caches.delete(k); } } } catch (e) {}
        try {
          if (window.indexedDB && indexedDB.databases) {
            for (const d of await indexedDB.databases()) { indexedDB.deleteDatabase(d.name); }
          }
        } catch (e) {}
        try {
          if (navigator.serviceWorker) {
            for (const r of await navigator.serviceWorker.getRegistrations()) { await r.unregister(); }
          }
        } catch (e) {}
      })();
      """;

  @Override
  public void clearSiteData() {
    eval(CLEAR_SITE_DATA_JS);
  }

  @Override
  public void findInPage(@NonNull String text, boolean caseSensitive, boolean backwards) {
    eval("window.find(" + jsonEscape(text) + ", " + caseSensitive + ", " + backwards + ", true);");
  }

  @Override
  public void clearFind() {
    eval("window.getSelection().removeAllRanges();");
  }

  @Override
  public void print() {
    eval("window.print();");
  }

  private void setupFileDrop() {
    addUserScriptInternal(FILE_DROP_JS.replace("__BLOCK__", Boolean.toString(!fileNavigation)));
    addUserScriptInternal(CONTEXT_MENU_JS);
    addUserScriptInternal(BROWSER_SHORTCUTS_JS);
  }

  private final List<Consumer<FileDrop>> fileDropListeners = new CopyOnWriteArrayList<>();

  @Override
  public void onFileDrop(@NonNull Consumer<FileDrop> listener) {
    final var first = fileDropListeners.isEmpty();
    fileDropListeners.add(listener);
    if (first) {
      // for the pages that load from now on, and the one that is showing
      setInitScript("window.__jauri_file_drop__ = true;");
      eval("window.__jauri_file_drop__ = true;");
    }
  }

  /** Tells {@link #onFileDrop} listeners which files were dropped. */
  protected final void fireFileDrop(List<java.nio.file.Path> paths, int x, int y) {
    deliver(fileDropListeners, new FileDrop(List.copyOf(paths), x, y));
  }

  /**
   * Script that tells Java the system theme. {@code prefers-color-scheme} follows the operating
   * system in all three web views, so one script serves every platform.
   */
  private static final String SYSTEM_THEME_JS =
      """
      (function() {
        'use strict';
        if (!window.matchMedia) {
          return;
        }
        var query = window.matchMedia('(prefers-color-scheme: dark)');
        function report() {
          var dark = query.matches;
          var root = document.documentElement;
          if (root) {
            root.setAttribute('data-system-theme', dark ? 'dark' : 'light');
          }
          window.__avaje_wv_theme__(dark);
        }
        function start() {
          report();
          if (query.addEventListener) {
            query.addEventListener('change', report);
          } else if (query.addListener) {
            query.addListener(report);
          }
        }
        if (document.documentElement) {
          start();
        } else {
          document.addEventListener('DOMContentLoaded', start);
        }
      })();
      """;

  private void setupSystemTheme() {
    bind(
        "__avaje_wv_theme__",
        json -> {
          final var dark = json.contains("true");
          dispatchImpl(
              () -> {
                if (systemDark != null && systemDark == dark) {
                  return;
                }
                systemDark = dark;
                if (followSystemTheme) {
                  setDarkAppearance(dark);
                }
                deliver(themeListeners, dark);
              });
          return "null";
        });
    addUserScriptInternal(SYSTEM_THEME_JS);
  }

  /** The drag mode of the web view being built, read by the constructor of {@link WebviewBase}. */
  static final ThreadLocal<DragRegionMode> BUILDING_DRAG_MODE = new ThreadLocal<>();

  /** Whether the web view being built keeps the navigation to dropped files, see the builder. */
  static final ThreadLocal<Boolean> BUILDING_FILE_NAVIGATION = new ThreadLocal<>();

  private final boolean fileNavigation =
      java.util.Objects.requireNonNullElse(BUILDING_FILE_NAVIGATION.get(), Boolean.FALSE);

  private final DragRegionMode dragRegionMode =
      java.util.Objects.requireNonNullElse(BUILDING_DRAG_MODE.get(), DragRegionMode.INHERIT_EXCEPT_CONTROLS);

  private void setupAppRegionDrag() {
    bind(
        "__avaje_wv_drag__",
        _ -> {
          startWindowDragImpl();
          return "null";
        });
    bind("__avaje_wv_window__", this::windowAction);
    addUserScriptInternal(APP_REGION_DRAG_JS.replace("__DRAG_MODE__", dragRegionMode.name()));
  }

  /** Runs a window button of {@code window.jauri.window}; the argument arrives as {@code ["name"]}. */
  private String windowAction(String json) {
    final var action = json.replaceAll("[\\[\\]\"\\s]", "");
    switch (action) {
      case "minimize" -> minimizeWindow();
      case "maximize" -> maximizeWindow();
      case "unmaximize" -> unmaximizeWindow();
      case "toggleMaximize" -> {
        if (isMaximized()) {
          unmaximizeWindow();
        } else {
          maximizeWindow();
        }
      }
      case "isMaximized" -> {
        return Boolean.toString(isMaximized());
      }
      case "state" -> {
        return "\"" + windowStateImpl().name().toLowerCase(java.util.Locale.ROOT) + "\"";
      }
      case "close" -> close();
      case "startDrag" -> startWindowDragImpl();
      default -> throw new IllegalArgumentException("Unknown window action: " + action);
    }
    return "null";
  }

  /**
   * Called by the subclass when a message arrives from the page. Picks the {@link BindCallback} the
   * JSON names and runs it.
   *
   * @param json the raw message the page posted
   */
  protected final void onMessage(String json) {
    // Runs inside a native upcall: an exception escaping here would terminate the JVM.
    try {
      final var id = jsonGet(json, "id");
      final var method = jsonGet(json, "method");
      final var params = jsonGet(json, "params");
      if (EVAL_RESULT.equals(method)) {
        completeEvaluation(id, params);
        return;
      }
      final var cb = bindings.get(method);
      if (cb != null) {
        dispatchImpl(() -> cb.onCall(id, params));
      } else if (!id.isEmpty()) {
        // Settle the Promise instead of leaving the page waiting forever, e.g. after an unbind.
        final var rejection =
            "{\"status\":404,\"message\":" + jsonEscape("No binding named " + method) + "}";
        dispatchImpl(() -> reject(id, new WebviewBindingException(rejection)));
      }
    } catch (final Throwable e) {
      log.log(ERROR, "Failed to handle a message of the page", e);
    }
  }

  @Override
  public void setHTML(@Nullable String html) {
    dispatchImpl(
        () -> {
          syncBindScript();
          javaNavigationPending = true;
          loadedHtml = html != null ? html : "";
          setHtmlImpl(loadedHtml);
        });
  }

  @Override
  public void navigate(@Nullable String url) {
    dispatchImpl(
        () -> {
          syncBindScript();
          javaNavigationPending = true;
          loadedHtml = null;
          navigateImpl(url == null ? "about:blank" : url);
        });
  }

  /** The last page that was handed over with {@link #setHTML}, for {@link #reload()}. */
  private volatile @Nullable String loadedHtml;

  @Override
  public void reload() {
    dispatchImpl(
        () -> {
          syncBindScript();
          javaNavigationPending = true;
          // A page that was handed over as a string has no address to load again, the engines
          // would reload an empty page; so it is handed over again.
          final var html = loadedHtml;
          final var url = getPageUrlImpl();
          if (html != null && (url.isEmpty() || url.startsWith("about:") || url.startsWith("data:"))) {
            setHtmlImpl(html);
          } else {
            reloadImpl();
          }
        });
  }

  @Override
  public String getPageUrl() {
    return callOnUIThread(this::getPageUrlImpl);
  }

  /**
   * Whether a {@code User-Agent} follows RFC 7231: products of the form {@code token} or {@code
   * token/token}, separated by spaces, with comments in parentheses. WebKitGTK ignores a custom
   * user agent that does not, for example {@code Zyneon/NEXApp/1.0}, which has two slashes, and
   * silently keeps the default one.
   *
   * @param userAgent the user agent string
   * @return {@code true} if WebKitGTK accepts it
   */
  protected static boolean isValidUserAgent(String userAgent) {
    if (userAgent == null || userAgent.isBlank()) {
      return false;
    }
    int i = 0;
    final int n = userAgent.length();
    while (i < n) {
      final char c = userAgent.charAt(i);
      if (c == ' ' || c == '\t') {
        i++;
      } else if (c == '(') {
        // a comment, which may nest and may escape characters with a backslash
        int depth = 0;
        while (i < n) {
          final char d = userAgent.charAt(i++);
          if (d == '\\' && i < n) {
            i++;
          } else if (d == '(') {
            depth++;
          } else if (d == ')' && --depth == 0) {
            break;
          }
        }
        if (depth != 0) {
          return false;
        }
      } else {
        int end = i;
        while (end < n && userAgent.charAt(end) != ' ' && userAgent.charAt(end) != '\t') {
          end++;
        }
        final var product = userAgent.substring(i, end);
        final int slash = product.indexOf('/');
        if (slash != product.lastIndexOf('/') || !isUserAgentProduct(product, slash)) {
          return false;
        }
        i = end;
      }
    }
    return true;
  }

  /** {@code token} or {@code token/token}, where {@code slash} is the index of the only slash or -1. */
  private static boolean isUserAgentProduct(String product, int slash) {
    if (slash < 0) {
      return isHttpToken(product);
    }
    return isHttpToken(product.substring(0, slash)) && isHttpToken(product.substring(slash + 1));
  }

  private static boolean isHttpToken(String text) {
    if (text.isEmpty()) {
      return false;
    }
    for (int k = 0; k < text.length(); k++) {
      final char ch = text.charAt(k);
      final boolean ok =
          (ch >= 'a' && ch <= 'z')
              || (ch >= 'A' && ch <= 'Z')
              || (ch >= '0' && ch <= '9')
              || "!#$%&'*+-.^_`|~".indexOf(ch) >= 0;
      if (!ok) {
        return false;
      }
    }
    return true;
  }

  @Override
  public void setUserAgent(@NonNull String userAgent) {
    dispatchImpl(
        () -> {
          try {
            setUserAgentImpl(userAgent);
          } catch (final RuntimeException e) {
            log.log(ERROR, "Could not set the user agent", e);
          }
        });
  }

  @Override
  public void setContentProtection(boolean enabled) {
    dispatchImpl(
        () -> {
          try {
            setContentProtectionImpl(enabled);
          } catch (final RuntimeException e) {
            log.log(ERROR, "Could not change content protection", e);
          }
        });
  }

  @Override
  public void setTitle(@NonNull String title) {
    dispatchImpl(() -> setTitleImpl(title));
  }

  @Override
  public void setMinSize(int width, int height) {
    dispatchImpl(() -> setMinSizeImpl(width, height));
  }

  @Override
  public void setMaxSize(int width, int height) {
    dispatchImpl(() -> setMaxSizeImpl(width, height));
  }

  @Override
  public void setSize(int width, int height) {
    dispatchImpl(() -> setSizeImpl(width, height));
  }

  @Override
  public void setFixedSize(int width, int height) {
    dispatchImpl(() -> setFixedSizeImpl(width, height));
  }

  /** Disables the maximize button. */
  void disableMaximize() {
    dispatchImpl(this::disableMaximizeImpl);
  }

  @Override
  public void setInitScript(@NonNull String script) {
    setInitScript(script, false);
  }

  @Override
  public void setInitScript(@NonNull String script, boolean allowNestedAccess) {
    final var wrapped = wrapInitScript(script, allowNestedAccess);
    dispatchImpl(() -> addUserScriptInternal(wrapped));
  }

  @Override
  public void eval(@NonNull String script) {
    dispatchImpl(() -> evalImpl(wrapEval(script)));
  }

  @Override
  public CompletableFuture<String> evalResult(@NonNull String expression) {
    final var id = "eval-" + evaluationIds.incrementAndGet();
    final var future = new UiThreadFuture<String>(this::onUIThread);
    evaluations.put(id, future);
    final var quotedId = jsonEscape(id);
    dispatchImpl(
        () -> {
          evalImpl(EVALUATE_JS.formatted(quotedId, expression));
          evalImpl(EVALUATE_PARSE_CHECK_JS.formatted(quotedId));
        });
    return future;
  }

  /**
   * Settles the future for an {@link #evalResult} call.
   *
   * @param id the id of the call the page awaits
   */
  private void completeEvaluation(String id, String params) {
    final var future = evaluations.remove(id);
    if (future == null) {
      return;
    }
    final var comma = params.indexOf(',');
    if (comma < 0) {
      future.completeExceptionally(new JavaScriptException("Malformed evalResult reply: " + params));
      return;
    }
    final var value = params.substring(comma + 1, params.length() - 1);
    if (params.charAt(1) == '0') {
      future.complete(value);
    } else {
      future.completeExceptionally(new JavaScriptException(WebviewUtil.jsonUnescape(value)));
    }
  }

  @Override
  public void bind(@NonNull String name, @NonNull WebviewBinding handler) {
    register(name, adapt(handler));
  }

  /** The material that is shown now, on the UI thread only. */
  private Backdrop shownBackdrop = Backdrop.NONE;
  /** Index of the user script that sets {@code data-backdrop}, {@code -1} until one was needed. */
  private int backdropScriptIdx = -1;

  @Override
  public void setBackdrop(@NonNull Backdrop first, @NonNull Backdrop... fallbacks) {
    java.util.Objects.requireNonNull(first, "backdrop");
    final var wishes = fallbacks.clone();
    dispatchImpl(
        () -> {
          final var picked = WebviewUtil.pickBackdrop(first, wishes);
          // One single material that is missing is a mistake worth a line. A list, AUTO and NONE
          // are the way to ask "if there is one", and stay silent.
          if (picked == Backdrop.NONE
              && wishes.length == 0
              && first != Backdrop.AUTO
              && first != Backdrop.NONE) {
            log.log(
                WARNING,
                "Backdrop {0} is not supported on this system, the window stays as it is",
                first);
          }
          if (picked == shownBackdrop) {
            return;
          }
          setBackdropImpl(picked);
          shownBackdrop = picked;
          updateBackdropScript(picked);
        });
  }

  /**
   * Draws {@code backdrop} behind the page, on the UI thread. Only called with a backdrop the
   * system supports or with {@link Backdrop#NONE}, never with {@link Backdrop#AUTO}, which
   * resolves to a material first, and never with the material that is already shown.
   *
   * @param backdrop the material, never {@code null}
   */
  protected abstract void setBackdropImpl(Backdrop backdrop);

  /**
   * Lets the page see the material in the {@code data-backdrop} attribute of {@code <html>}: in
   * every page that loads from now on and in the one that is open.
   */
  private void updateBackdropScript(Backdrop backdrop) {
    final var script = backdropScript(backdrop);
    if (backdropScriptIdx < 0) {
      backdropScriptIdx = userScripts.size();
      userScripts.add(script);
    } else {
      userScripts.set(backdropScriptIdx, script);
    }
    rebuildAllUserScripts();
    evalImpl(script);
  }

  /**
   * The script that sets or removes {@code data-backdrop}. {@code <html>} may not exist yet when a
   * document-start script runs, so it waits for it.
   */
  private static String backdropScript(Backdrop backdrop) {
    final var value = backdrop == Backdrop.NONE ? "null" : jsonEscape(backdrop.attributeValue());
    return """
        (function(value) {
          function apply() {
            var root = document.documentElement;
            if (!root) {
              return false;
            }
            if (value === null) {
              root.removeAttribute('data-backdrop');
            } else {
              root.setAttribute('data-backdrop', value);
            }
            return true;
          }
          if (!apply()) {
            var observer = new MutationObserver(function() {
              if (apply()) {
                observer.disconnect();
              }
            });
            observer.observe(document, { childList: true });
          }
        })(%s);
        """
        .formatted(value);
  }

  @Override
  public void bindAsync(@NonNull String name, @NonNull AsyncWebviewBinding handler) {
    register(name, adaptAsync(handler));
  }

  /**
   * Registers an app scheme before the first navigation. Only called by the builder, and only on
   * platforms where {@link WebviewUtil#assetsSupported()} is {@code true}.
   *
   * @param scheme the validated scheme name
   * @param handler the handler of its requests
   */
  protected void registerAssets(String scheme, WebviewAssetHandler handler) {
    throw new UnsupportedOperationException("App schemes are not supported on this platform");
  }

  private void register(String name, BindCallback callback) {
    bindings.put(name, callback);
    dispatchImpl(
        () -> {
          rebuildBindScript();
          evalImpl(
              "if (window.__webview__ && !window.hasOwnProperty("
                  + jsonEscape(name)
                  + ")) { window.__webview__.onBind("
                  + jsonEscape(name)
                  + "); }");
        });
  }

  @Override
  public void unbind(@NonNull String name) {
    bindings.remove(name);
    dispatchImpl(
        () -> {
          rebuildBindScript();
          evalImpl(
              "if (window.__webview__) { window.__webview__.onUnbind(" + jsonEscape(name) + "); }");
        });
  }

  @Override
  public void openDevTools() {
    if (!developerTools) {
      log.log(WARNING, "openDevTools() needs enableDeveloperTools(true)");
      return;
    }
    dispatchImpl(this::openDevToolsImpl);
  }

  /** Opens the developer tools window, on the UI thread. */
  protected abstract void openDevToolsImpl();

  @Override
  public void dispatch(@NonNull Runnable handler) {
    dispatchImpl(handler);
  }

  @Override
  public abstract MemorySegment nativeWindowPointer();

  @Override
  public abstract void run();

  @Override
  public abstract void close();

  @Override
  public abstract void setDarkAppearance(boolean shouldAppearDark);

  @Override
  public abstract Webview maximizeWindow();

  @Override
  public abstract Webview unmaximizeWindow();

  @Override
  public abstract boolean isMaximized();

  @Override
  public abstract Webview fullscreen();

  @Override
  public abstract Webview minimizeWindow();

  @Override
  public Webview unminimizeWindow() {
    return restoreWindow();
  }

  @Override
  public abstract boolean isHidden();

  @Override
  public Webview showWindow() {
    visibleRequested = true;
    dispatchImpl(this::showWindowImpl);
    return this;
  }

  @Override
  public Webview hideWindow() {
    visibleRequested = false;
    dispatchImpl(this::hideWindowImpl);
    return this;
  }

  @Override
  public Webview restoreWindow() {
    dispatchImpl(this::restoreWindowImpl);
    return this;
  }

  @Override
  public boolean isMinimized() {
    return callOnUIThread(this::isMinimizedImpl);
  }

  @Override
  public Webview exitFullscreen() {
    dispatchImpl(this::exitFullscreenImpl);
    return this;
  }

  @Override
  public boolean isFullscreen() {
    return callOnUIThread(this::isFullscreenImpl);
  }

  @Override
  public Webview focusWindow() {
    dispatchImpl(this::focusWindowImpl);
    return this;
  }

  @Override
  public WindowSize getSize() {
    return callOnUIThread(this::getSizeImpl);
  }

  @Override
  public void onCloseRequested(@NonNull BooleanSupplier allowClose) {
    closeRequestedListeners.add(allowClose);
  }

  @Override
  public void onResize(@NonNull Consumer<WindowSize> listener) {
    resizeListeners.add(listener);
  }

  @Override
  public void onFocusChanged(@NonNull Consumer<Boolean> listener) {
    focusListeners.add(listener);
  }

  // Remembering the window: size, maximized state and position between runs.
  private volatile Path windowStateFile;
  /** Writes the state a moment after the last change, so a window that never closes is saved too. */
  private static final java.util.concurrent.ScheduledExecutorService STATE_TIMER =
      java.util.concurrent.Executors.newSingleThreadScheduledExecutor(
          r -> {
            final var thread = new Thread(r, "jauri-window-state");
            thread.setDaemon(true);
            return thread;
          });

  private java.util.concurrent.@Nullable ScheduledFuture<?> pendingStateSave;
  /** Size and position the window had the last time it was neither maximized nor minimized. */
  private int[] normalBounds; // width, height, x, y; x and y are Integer.MIN_VALUE when unknown

  /**
   * The position of the window on the screen in pixels, on the UI thread.
   *
   * @return {@code {x, y}}, or {@code null} when the platform does not let apps ask
   */
  protected int @Nullable [] getPositionImpl() {
    return null;
  }

  /**
   * Moves the window, on the UI thread. Does nothing where the platform does not let apps place
   * windows.
   *
   * @param x the left edge in pixels
   * @param y the top edge in pixels
   */
  protected void setPositionImpl(int x, int y) {}

  /**
   * The area of all screens together in pixels, on the UI thread.
   *
   * @return {@code {x, y, width, height}}, or {@code null} when unknown
   */
  protected int @Nullable [] getScreenAreaImpl() {
    return null;
  }

  private static Path stateFile(String id, @Nullable Path directory) {
    final var dir =
        directory != null
            ? directory.resolve(".jauri-webview")
            : Path.of(System.getProperty("user.home", "."), ".jauri-webview");
    return dir.resolve("window-" + id.replaceAll("[^A-Za-z0-9._-]", "_") + ".properties");
  }

  /**
   * Applies the state saved by an earlier run, if there is one.
   *
   * @return {@code true} if a state was found and is applied
   */
  final boolean restoreWindowState(String id, @Nullable Path directory, boolean resizable) {
    final var file = stateFile(id, directory);
    final var props = new Properties();
    try (var in = Files.newInputStream(file)) {
      props.load(in);
    } catch (final IOException | RuntimeException e) {
      return false;
    }
    try {
      final var width = Integer.parseInt(props.getProperty("width", "0"));
      final var height = Integer.parseInt(props.getProperty("height", "0"));
      final var maximized = Boolean.parseBoolean(props.getProperty("maximized", "false"));
      final var x = Integer.parseInt(props.getProperty("x", String.valueOf(Integer.MIN_VALUE)));
      final var y = Integer.parseInt(props.getProperty("y", String.valueOf(Integer.MIN_VALUE)));
      dispatchImpl(
          () -> {
            if (resizable && width >= 200 && height >= 100) {
              setSizeImpl(width, height);
            }
            final var screen = getScreenAreaImpl();
            // Place it only if enough of it is on a screen, a monitor may be gone since then
            if (screen != null
                && x != Integer.MIN_VALUE
                && y != Integer.MIN_VALUE
                && x + 100 < screen[0] + screen[2]
                && x + Math.max(width, 200) > screen[0] + 100
                && y + 50 < screen[1] + screen[3]
                && y >= screen[1] - 20) {
              setPositionImpl(x, y);
            }
            if (maximized && resizable) {
              maximizeWindow();
            }
          });
      return true;
    } catch (final NumberFormatException e) {
      log.log(WARNING, "Ignoring the damaged window state {0}", file);
      return false;
    }
  }

  /** Writes the window state when the window closes. */
  final void rememberWindowOnClose(String id, @Nullable Path directory) {
    windowStateFile = stateFile(id, directory);
    resizeListeners.add(
        size -> {
          sampleNormalBounds(size);
          scheduleStateSave();
        });
    moveListeners.add(
        _ -> {
          sampleNormalBounds(null);
          scheduleStateSave();
        });
    windowStateListeners.add(_ -> scheduleStateSave());
  }

  /** Saves the state shortly after the last change; a new change moves the time back. */
  private synchronized void scheduleStateSave() {
    if (windowStateFile == null) {
      return;
    }
    if (pendingStateSave != null) {
      pendingStateSave.cancel(false);
    }
    pendingStateSave =
        STATE_TIMER.schedule(
            () -> {
              try {
                dispatchImpl(this::autosaveWindowState);
              } catch (final RuntimeException e) {
                log.log(DEBUG, "Could not queue the window state", e);
              }
            },
            800,
            java.util.concurrent.TimeUnit.MILLISECONDS);
  }

  /** Writes the state on the UI thread, the window stays remembered. */
  private void autosaveWindowState() {
    final var file = windowStateFile;
    if (file != null) {
      writeWindowState(file);
    }
  }

  private void sampleNormalBounds() {
    sampleNormalBounds(null);
  }

  /** Notes the bounds, unless the window is maximized, minimized or full screen. */
  private void sampleNormalBounds(@Nullable WindowSize reported) {
    try {
      if (isMaximized() || isMinimized() || isFullscreen()) {
        return;
      }
      final var size = reported != null ? reported : getSizeImpl();
      final var pos = getPositionImpl();
      normalBounds =
          new int[] {
            size.width(),
            size.height(),
            pos != null ? pos[0] : Integer.MIN_VALUE,
            pos != null ? pos[1] : Integer.MIN_VALUE
          };
    } catch (final RuntimeException e) {
      log.log(DEBUG, "Could not read the window bounds", e);
    }
  }

  /**
   * Saves the window state if the builder asked for it. Platform views call it first thing when
   * the window closes, on the UI thread while the window still exists.
   */
  protected final void saveWindowState() {
    final var file = windowStateFile;
    if (file == null) {
      return;
    }
    windowStateFile = null;
    synchronized (this) {
      if (pendingStateSave != null) {
        pendingStateSave.cancel(false);
      }
    }
    writeWindowState(file);
  }

  /** Collects what is known about the window and writes it to {@code file}. */
  private void writeWindowState(Path file) {
    try {
      final var maximized = isMaximized();
      if (normalBounds == null) {
        sampleNormalBounds(); // never resized: what the window has now
      } else if (!maximized && !isMinimized() && !isFullscreen()) {
        // The size came with the resize events; only the position can have moved without one.
        final var pos = getPositionImpl();
        if (pos != null) {
          normalBounds[2] = pos[0];
          normalBounds[3] = pos[1];
        }
      }
      final var props = new Properties();
      props.setProperty("maximized", Boolean.toString(maximized));
      final var bounds = normalBounds;
      if (bounds != null) {
        props.setProperty("width", Integer.toString(bounds[0]));
        props.setProperty("height", Integer.toString(bounds[1]));
        if (bounds[2] != Integer.MIN_VALUE) {
          props.setProperty("x", Integer.toString(bounds[2]));
          props.setProperty("y", Integer.toString(bounds[3]));
        }
      }
      Files.createDirectories(file.getParent());
      // through a temporary file, a process that ends in the middle cannot leave a damaged state
      final var temp = file.resolveSibling(file.getFileName() + ".tmp");
      try (var out = Files.newOutputStream(temp)) {
        props.store(out, "Window state of Jauri Webview");
      }
      try {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
      } catch (final AtomicMoveNotSupportedException e) {
        Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
      }
    } catch (final IOException | RuntimeException e) {
      log.log(WARNING, "Could not save the window state to " + file, e);
    }
  }

  /** What a file dialog asks the user for. */
  protected enum DialogMode {
    /** One existing file. */
    OPEN,
    /** Several existing files. */
    OPEN_MANY,
    /** A path to write to. */
    SAVE,
    /** An existing folder. */
    FOLDER
  }

  /**
   * Shows a file dialog, on the UI thread, and reports the choice when the user is done. The
   * default has no dialog and reports a cancel.
   *
   * @param mode what to ask for
   * @param title the title, or {@code null}
   * @param directory the folder the dialog starts in, or {@code null}; may not exist
   * @param suggestedName the file name to start with for {@link DialogMode#SAVE}, or {@code null}
   * @param filters the file types, may be empty
   * @param done called once with the chosen paths, empty for a cancel; may be called later, from
   *     the UI thread
   */
  protected void showFileDialogImpl(
      DialogMode mode,
      @Nullable String title,
      @Nullable Path directory,
      @Nullable String suggestedName,
      List<FileFilter> filters,
      Consumer<List<Path>> done) {
    log.log(WARNING, "File dialogs are not available on this platform");
    done.accept(List.of());
  }

  private CompletableFuture<List<Path>> fileDialog(
      DialogMode mode,
      @Nullable String title,
      @Nullable Path directory,
      @Nullable String name,
      FileFilter[] filters) {
    final var result = new CompletableFuture<List<Path>>();
    final var list = List.of(filters.clone());
    final var start = directory != null && Files.isDirectory(directory) ? directory : null;
    dispatchImpl(
        () -> {
          try {
            showFileDialogImpl(mode, title, start, name, list, result::complete);
          } catch (final Throwable t) {
            log.log(ERROR, "The file dialog failed", t);
            result.complete(List.of());
          }
        });
    return result;
  }

  @Override
  public CompletableFuture<Optional<Path>> openFile(@Nullable String title, @NonNull FileFilter... filters) {
    return openFile(title, null, filters);
  }

  @Override
  public CompletableFuture<Optional<Path>> openFile(
      @Nullable String title, @Nullable Path directory, @NonNull FileFilter... filters) {
    return fileDialog(DialogMode.OPEN, title, directory, null, filters)
        .thenApply(l -> l.stream().findFirst());
  }

  @Override
  public CompletableFuture<List<Path>> openFiles(@Nullable String title, @NonNull FileFilter... filters) {
    return openFiles(title, null, filters);
  }

  @Override
  public CompletableFuture<List<Path>> openFiles(
      @Nullable String title, @Nullable Path directory, @NonNull FileFilter... filters) {
    return fileDialog(DialogMode.OPEN_MANY, title, directory, null, filters);
  }

  @Override
  public CompletableFuture<Optional<Path>> saveFile(
      @Nullable String title, @Nullable String suggestedName, @NonNull FileFilter... filters) {
    return saveFile(title, null, suggestedName, filters);
  }

  @Override
  public CompletableFuture<Optional<Path>> saveFile(
      @Nullable String title,
      @Nullable Path directory,
      @Nullable String suggestedName,
      @NonNull FileFilter... filters) {
    return fileDialog(DialogMode.SAVE, title, directory, suggestedName, filters)
        .thenApply(l -> l.stream().findFirst());
  }

  @Override
  public CompletableFuture<Optional<Path>> pickFolder(@Nullable String title) {
    return pickFolder(title, null);
  }

  @Override
  public CompletableFuture<Optional<Path>> pickFolder(
      @Nullable String title, @Nullable Path directory) {
    return fileDialog(DialogMode.FOLDER, title, directory, null, new FileFilter[0])
        .thenApply(l -> l.stream().findFirst());
  }

  @Override
  public void setTitleBar(@NonNull TitleBar titleBar) {
    java.util.Objects.requireNonNull(titleBar, "titleBar");
    dispatchImpl(() -> setTitleBarImpl(titleBar));
  }

  /** Whether a borderless window shows the buttons of the system, set by the builder. */
  protected volatile boolean titleBarOverlay;

  @Override
  public void setTitleBarOverlay(boolean overlay) {
    titleBarOverlay = overlay;
    dispatchImpl(() -> setTitleBarOverlayImpl(overlay));
  }

  /**
   * Shows or hides the buttons of the system over a borderless window, on the UI thread. Only the
   * Windows view does something.
   *
   * @param overlay {@code true} to show them
   */
  protected void setTitleBarOverlayImpl(boolean overlay) {}

  /** Called on the UI thread each time a page finished loading, before the listeners hear of it. */
  protected void onPageLoadedImpl() {}

  /** The color behind the page as {@code 0xRRGGBB}, or -1 while the app set none. */
  protected volatile int backgroundRgb = -1;

  @Override
  public void setBackgroundColor(int rgb) {
    final var color = rgb & 0xFFFFFF;
    backgroundRgb = color;
    dispatchImpl(() -> setBackgroundColorImpl(color));
  }

  /**
   * Paints the color behind the page, on the UI thread. A view that is see-through, because the
   * window is transparent or shows a backdrop, leaves it alone and uses {@link #backgroundRgb}
   * when the backdrop goes away.
   *
   * @param rgb the color as {@code 0xRRGGBB}
   */
  protected void setBackgroundColorImpl(int rgb) {}

  @Override
  public void setCornerStyle(@NonNull CornerStyle cornerStyle) {
    java.util.Objects.requireNonNull(cornerStyle, "cornerStyle");
    dispatchImpl(() -> setCornerStyleImpl(cornerStyle));
  }

  /**
   * Colors the title bar, on the UI thread. Only the Windows view does something.
   *
   * @param titleBar the colors, never {@code null}
   */
  protected void setTitleBarImpl(TitleBar titleBar) {}

  /**
   * Rounds or squares the corners, on the UI thread. Only the Windows view does something.
   *
   * @param cornerStyle the corners, never {@code null}
   */
  protected void setCornerStyleImpl(CornerStyle cornerStyle) {}

  @Override
  public void onThemeChanged(@NonNull Consumer<Boolean> listener) {
    themeListeners.add(listener);
  }

  @Override
  public void onPageLoaded(@NonNull Consumer<String> listener) {
    pageLoadedListeners.add(listener);
  }

  @Override
  public void onNavigate(@NonNull Predicate<String> allow) {
    navigationChecks.add(allow);
  }

  @Override
  public void onNewWindow(@NonNull Consumer<String> listener) {
    newWindowListeners.add(listener);
  }

  /**
   * Asks every {@link #onNavigate} check whether the page or one of its iframes may navigate to
   * {@code url}. Loads started by {@link #navigate} or {@link #setHTML} are always allowed. A throwing
   * check is logged and counts as allowing the navigation.
   *
   * @return {@code false} if any check blocked the navigation
   * @param url the address to load
   */
  protected final boolean fireNavigationRequested(String url) {
    if (javaNavigationPending) {
      javaNavigationPending = false;
      return true;
    }
    for (final var check : navigationChecks) {
      try {
        if (!check.test(url)) {
          return false;
        }
      } catch (final Throwable t) {
        log.log(ERROR, "onNavigate check failed", t);
      }
    }
    return true;
  }

  /**
   * Reports a {@code target="_blank"} link or {@code window.open} call. The caller always blocks
   * the in-app popup. With no {@link #onNewWindow} listener, web and mail links open in the
   * default browser instead.
   *
   * @param url the address to load
   */
  protected final void fireNewWindowRequested(String url) {
    if (!newWindowListeners.isEmpty()) {
      deliver(newWindowListeners, url);
      return;
    }
    try {
      WebviewUtil.openExternal(new URI(url));
    } catch (final IllegalArgumentException e) {
      log.log(DEBUG, "Ignoring new window for {0}", url);
    } catch (final Throwable t) {
      log.log(WARNING, "Could not open " + url + " in the default browser", t);
    }
  }

  /**
   * Asks every {@link #onCloseRequested} check whether a user-initiated close may go ahead. A
   * throwing check is logged and counts as allowing the close.
   *
   * @return {@code false} if any check vetoed the close
   */
  protected final boolean fireCloseRequested() {
    for (final var check : closeRequestedListeners) {
      try {
        if (!check.getAsBoolean()) {
          return false;
        }
      } catch (final Throwable t) {
        log.log(ERROR, "onCloseRequested check failed", t);
      }
    }
    return true;
  }

  /**
   * Reports the content size to {@link #onResize} listeners when it has changed.
   *
   * @param width the initial width in pixels
   * @param height the initial height in pixels
   */
  protected final void fireResized(int width, int height) {
    if (resizeListeners.isEmpty()) {
      // Nothing is recorded before the first listener, so it still gets the current size, e.g.
      // when the window is revealed after the builder already sized it.
      return;
    }
    final var size = new WindowSize(width, height);
    if (size.equals(lastSize)) {
      return;
    }
    lastSize = size;
    deliver(resizeListeners, size);
  }

  @Override
  public @Nullable WindowPosition getPosition() {
    return callOnUIThread(
        () -> {
          final var pos = getPositionImpl();
          return pos == null ? null : new WindowPosition(pos[0], pos[1]);
        });
  }

  @Override
  public void setPosition(int x, int y) {
    runOnUIThread(() -> setPositionImpl(x, y));
  }

  @Override
  public void center() {
    runOnUIThread(this::centerImpl);
  }

  @Override
  public void onMoved(@NonNull Consumer<WindowPosition> listener) {
    moveListeners.add(listener);
  }

  @Override
  public void setAlwaysOnTop(boolean alwaysOnTop) {
    runOnUIThread(() -> setAlwaysOnTopImpl(alwaysOnTop));
  }

  @Override
  public void setResizable(boolean resizable) {
    runOnUIThread(() -> setResizableImpl(resizable));
  }

  /** Centers the window, on the UI thread. Does nothing where the platform cannot place it. */
  protected void centerImpl() {}

  /**
   * Runs the task right away when called on the UI thread, so that a call such as {@code
   * setPosition} followed by {@code getPosition} in a listener sees the change, else queues it.
   */
  private void runOnUIThread(Runnable task) {
    if (onUIThread()) {
      task.run();
    } else {
      dispatchImpl(task);
    }
  }

  /** Puts the window above the others or not, on the UI thread. */
  protected void setAlwaysOnTopImpl(boolean alwaysOnTop) {}

  /** Allows resizing by the user or not, on the UI thread. */
  protected void setResizableImpl(boolean resizable) {}

  /** Tells {@link #onMoved} listeners where the window is now, when that is a new place. */
  protected final void fireMoved() {
    if (moveListeners.isEmpty()) {
      return;
    }
    final int[] pos;
    try {
      pos = getPositionImpl();
    } catch (final RuntimeException e) {
      return;
    }
    if (pos == null) {
      return;
    }
    final var position = new WindowPosition(pos[0], pos[1]);
    if (position.equals(lastPosition)) {
      return;
    }
    lastPosition = position;
    deliver(moveListeners, position);
  }

  /**
   * The state of the window, on the UI thread. Full screen wins over minimized, minimized over
   * maximized.
   */
  protected WindowState windowStateImpl() {
    if (isFullscreenImpl()) {
      return WindowState.FULLSCREEN;
    }
    if (isMinimizedImpl()) {
      return WindowState.MINIMIZED;
    }
    return isMaximized() ? WindowState.MAXIMIZED : WindowState.NORMAL;
  }

  /**
   * Looks at the window and reports a change of its state to the {@link #onWindowState}, {@link
   * #onMaximized} and {@link #onUnmaximized} listeners and to a borderless page. Platform views
   * call it on the UI thread whenever the system may have maximized, minimized, restored or
   * full-screened the window; it is cheap and reports nothing when nothing changed.
   */
  protected final void fireWindowStateMaybeChanged() {
    if (!borderless && windowStateListeners.isEmpty() && maximizedListeners.isEmpty()) {
      return;
    }
    final WindowState state;
    final boolean maximized;
    try {
      state = windowStateImpl();
      maximized = isMaximized();
    } catch (final RuntimeException e) {
      log.log(DEBUG, "Could not read the window state", e);
      return;
    }
    final var stateChanged = state != lastWindowState;
    final var maximizedChanged = maximized != lastMaximized;
    if (!stateChanged && !maximizedChanged) {
      return;
    }
    lastWindowState = state;
    lastMaximized = maximized;
    if (stateChanged) {
      deliver(windowStateListeners, state);
    }
    if (maximizedChanged) {
      deliver(maximizedListeners, maximized);
    }
    if (borderless) {
      evalImpl(STATE_EVENT_JS.formatted(state.name().toLowerCase(java.util.Locale.ROOT), maximized));
    }
  }

  /** Tells the page of a borderless window; {@code %1$s} is the state, {@code %2$s} maximized. */
  private static final String STATE_EVENT_JS =
      "if (window.jauri && window.jauri.window && window.jauri.window.__state__) {"
          + " window.jauri.window.__state__('%1$s', %2$s); }";

  @Override
  public void onLoadFailed(@NonNull Consumer<LoadFailure> listener) {
    loadFailedListeners.add(listener);
  }

  @Override
  public void onCrashed(@NonNull Consumer<String> listener) {
    crashedListeners.add(listener);
  }

  /** Tells {@link #onLoadFailed} listeners that a page did not load; never for a cancelled one. */
  protected final void fireLoadFailed(String url, int code, String description) {
    log.log(DEBUG, "Page failed to load: {0} ({1}, {2})", url, code, description);
    deliver(loadFailedListeners, new LoadFailure(url, code, description));
  }

  /** Tells {@link #onCrashed} listeners that the rendering process is gone. */
  protected final void fireCrashed(String reason) {
    log.log(WARNING, "The rendering process of the web view stopped: {0}", reason);
    deliver(crashedListeners, reason);
  }

  @Override
  public WindowState getWindowState() {
    return callOnUIThread(this::windowStateImpl);
  }

  @Override
  public void onWindowState(@NonNull Consumer<WindowState> listener) {
    windowStateListeners.add(listener);
  }

  @Override
  public void onMaximized(@NonNull Runnable listener) {
    maximizedListeners.add(
        maximized -> {
          if (maximized) {
            listener.run();
          }
        });
  }

  @Override
  public void onUnmaximized(@NonNull Runnable listener) {
    maximizedListeners.add(
        maximized -> {
          if (!maximized) {
            listener.run();
          }
        });
  }

  /** Reports focus to {@link #onFocusChanged} listeners when it has changed. */
  protected final void fireFocusChanged(boolean focused) {
    if (lastFocused != null && lastFocused == focused) {
      return;
    }
    lastFocused = focused;
    deliver(focusListeners, focused);
  }

  /**
   * Reports a finished page load to {@link #onPageLoaded} listeners.
   *
   * @param url the address to load
   */
  protected final void firePageLoaded(String url) {
    onPageLoadedImpl();
    if (!contextMenuEnabled) {
      evalImpl("window.__jauri_context_menu__ = false;");
    }
    if (!browserShortcutsEnabled) {
      evalImpl("window.__jauri_shortcuts__ = false;");
    }
    if (!fileDropListeners.isEmpty()) {
      // the init script can miss a page that is already loading, a drop comes after the load
      evalImpl("window.__jauri_file_drop__ = true;");
    }
    // Safety net: the document-start script can miss a page, this one reaches the loaded page.
    if (shownBackdrop != Backdrop.NONE) {
      evalImpl(backdropScript(shownBackdrop));
    }
    deliver(pageLoadedListeners, url);
  }

  /** Hands {@code value} to each listener, logging failures so none reach native code. */
  private static <T> void deliver(List<Consumer<T>> listeners, T value) {
    for (final var listener : listeners) {
      try {
        listener.accept(value);
      } catch (final Throwable t) {
        log.log(ERROR, "Window event listener failed", t);
      }
    }
  }

  /**
   * Runs {@code task} on the UI thread and returns its result.
   *
   * @throws IllegalStateException when the UI thread doesn't respond, for example because the
   *     window has closed or {@link #run()} hasn't started yet
   */
  protected final <T> T callOnUIThread(Supplier<T> task) {
    if (onUIThread()) {
      return task.get();
    }
    final var result = new CompletableFuture<T>();
    dispatchImpl(
        () -> {
          try {
            result.complete(task.get());
          } catch (final Throwable t) {
            result.completeExceptionally(t);
          }
        });
    try {
      return result.get(5, TimeUnit.SECONDS);
    } catch (final TimeoutException e) {
      throw new IllegalStateException(
          "The webview UI thread did not respond; is the window closed or run() not started?", e);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(e);
    } catch (final ExecutionException e) {
      throw e.getCause() instanceof final RuntimeException re
          ? re
          : new IllegalStateException(e.getCause());
    }
  }

  @Override
  public void startWindowDrag() {
    dispatchImpl(this::startWindowDragImpl);
  }

  @Override
  public abstract void setIcon(Path path);

  @Override
  public void setIcon(URI uri) {
    try {
      setIcon(resolveIconPath(uri));
    } catch (final Exception e) {
      log.log(WARNING, "setIcon failed for URI {0}: {1}", uri, e.getMessage());
    }
  }

  /**
   * Resolves a resource {@link URI} to a real filesystem {@link Path}. Resources inside a jar are
   * copied to a temp file, since Win32 {@code LoadImageW} and Cocoa {@code NSImage} both want a
   * file on disk.
   *
   * @param uri a {@code file:} URI or a resource URI
   * @return a file on disk
   * @throws java.io.IOException if a resource cannot be copied
   */
  protected static Path resolveIconPath(URI uri) throws IOException {
    if ("file".equals(uri.getScheme())) {
      return Path.of(uri);
    }

    final var uriStr = uri.toString();
    final var slash = uriStr.lastIndexOf('/');
    final var fileName = slash >= 0 ? uriStr.substring(slash + 1) : uriStr;
    final var dot = fileName.lastIndexOf('.');
    final var suffix = dot >= 0 ? fileName.substring(dot) : "";

    final var tmp = Files.createTempFile("webview-icon-", suffix);
    tmp.toFile().deleteOnExit();
    try (var in = uri.toURL().openStream()) {
      Files.copy(in, tmp, StandardCopyOption.REPLACE_EXISTING);
    }
    return tmp;
  }

  /**
   * Loads a URL; always called on the UI thread.
   *
   * @param url the address to load
   */
  protected abstract void navigateImpl(String url);

  /** Loads the current page again, on the UI thread. */
  protected abstract void reloadImpl();

  protected abstract String getPageUrlImpl();

  protected abstract void setUserAgentImpl(String userAgent);

  /**
   * Sets the window title.
   *
   * @param title the window title
   */
  protected abstract void setTitleImpl(String title);

  protected abstract void setContentProtectionImpl(boolean enabled);

  /**
   * Resizes the window.
   *
   * @param width the initial width in pixels
   * @param height the initial height in pixels
   */
  protected abstract void setSizeImpl(int width, int height);

  /**
   * Sets the minimum size the user can resize to.
   *
   * @param width the initial width in pixels
   * @param height the initial height in pixels
   */
  protected abstract void setMinSizeImpl(int width, int height);

  /**
   * Sets the maximum size the user can resize to.
   *
   * @param width the initial width in pixels
   * @param height the initial height in pixels
   */
  protected abstract void setMaxSizeImpl(int width, int height);

  /**
   * Fixes the window to one size.
   *
   * @param width the initial width in pixels
   * @param height the initial height in pixels
   */
  protected abstract void setFixedSizeImpl(int width, int height);

  /** Removes or disables the maximize button. */
  protected abstract void disableMaximizeImpl();

  /**
   * Loads an HTML string as the page.
   *
   * @param html the HTML document
   */
  protected abstract void setHtmlImpl(String html);

  /** Starts moving the window with the mouse, for custom title bars. */
  protected abstract void startWindowDragImpl();

  protected abstract void showWindowImpl();

  protected abstract void hideWindowImpl();

  protected abstract void restoreWindowImpl();

  protected abstract boolean isMinimizedImpl();

  protected abstract void exitFullscreenImpl();

  protected abstract boolean isFullscreenImpl();

  protected abstract void focusWindowImpl();

  protected abstract WindowSize getSizeImpl();

  /**
   * Runs a script in the page; always called on the UI thread.
   *
   * @param js the script source
   */
  protected abstract void evalImpl(String js);

  protected abstract boolean onUIThread();

  /**
   * Schedule {@code r} to run on the UI thread.
   *
   * @param r the task to run
   */
  protected abstract void dispatchImpl(Runnable r);

  /**
   * Add a user script run at document-start, top frame only.
   *
   * @param js the script source
   */
  protected abstract void nativeAddUserScript(String js);

  /** Remove all previously added user scripts. */
  protected abstract void nativeRemoveAllUserScripts();

  /**
   * Settle the JS promise waiting on a binding call.
   *
   * @param id the request id the call was made with
   * @param status 0 for success, anything else for failure
   * @param result JSON result, or the error message when status is non-zero
   */
  void returnResult(String id, int status, @Nullable String result) {
    final var escaped = result == null || result.isEmpty() ? "undefined" : jsonEscape(result);
    final var js =
        "window.__webview__.onReply(" + jsonEscape(id) + ", " + status + ", " + escaped + ")";
    dispatchImpl(() -> evalImpl(js));
  }

  private void syncBindScript() {
    userScripts.set(bindScriptIdx, buildBindScript());
    rebuildAllUserScripts();
  }

  /**
   * Remembers a user script and installs it.
   *
   * @param js the script source
   */
  private void addUserScriptInternal(String js) {
    userScripts.add(js);
    nativeAddUserScript(js);
  }

  /** Re-installs the script that declares the bindings. */
  private void rebuildBindScript() {
    final var newScript = buildBindScript();
    if (bindScriptIdx >= 0) {
      userScripts.set(bindScriptIdx, newScript);
    } else {
      bindScriptIdx = userScripts.size();
      userScripts.add(newScript);
    }
    rebuildAllUserScripts();
  }

  /** Re-installs all user scripts, e.g. after the bindings changed. */
  private void rebuildAllUserScripts() {
    nativeReplaceUserScripts(userScripts);
  }

  /**
   * Replaces the installed user scripts with {@code scripts}. The default removes first; a native
   * view that keeps loading pages while this runs overrides it to install the new ones before it
   * removes the old ones, so no page is created without them.
   *
   * @param scripts the scripts that should be installed afterwards
   */
  protected void nativeReplaceUserScripts(List<String> scripts) {
    nativeRemoveAllUserScripts();
    for (final String s : scripts) nativeAddUserScript(s);
  }

  /** Route the page's console output to System.Logger. */
  private void redirectConsole() {
    bind(
        "__$io_avaje_webview$log__",
        json -> {
          final var comma = json.indexOf(",");
          if (comma == -1 || json.charAt(0) != '[') {
            log.log(ERROR, "[Webview] " + json);
            return "\"ok\"";
          }
          final var function = json.substring(2, comma - 1);
          final var contents = json.substring(comma + 1, json.length() - 1);
          final var message = "[Webview | console." + function + "] " + contents;
          switch (function) {
            case "log", "info" -> log.log(INFO, message);
            case "warn" -> log.log(WARNING, message);
            case "error" -> log.log(ERROR, message);
            case "debug" -> log.log(DEBUG, message);
            default -> log.log(TRACE, "[unknown console function] " + message);
          }
          return "\"ok\"";
        });
    // An init script, so the override survives navigation instead of applying to one page.
    addUserScriptInternal(CONSOLE_REDIRECT_JS);
  }

  /**
   * Adapt a WebviewBinding to a BindCallback, turning a thrown exception into a rejection.
   *
   * @param wb the binding to wrap
   * @return the callback for the native bridge
   */
  private BindCallback adapt(WebviewBinding wb) {
    return (id, req) -> {
      try {
        resolve(id, wb.apply(WebviewUtil.forceSafeChars(req)));
      } catch (final Throwable e) {
        reject(id, e);
      }
    };
  }

  /**
   * Adapt an AsyncWebviewBinding to a BindCallback. The handler starts on the UI thread, the
   * Promise settles whenever its stage completes.
   *
   * @param wb the binding to wrap
   * @return the callback for the native bridge
   */
  private BindCallback adaptAsync(AsyncWebviewBinding wb) {
    return (id, req) -> {
      final CompletionStage<String> stage;
      try {
        stage = wb.apply(WebviewUtil.forceSafeChars(req));
      } catch (final Throwable e) {
        reject(id, e);
        return;
      }
      if (stage == null) {
        resolve(id, null);
        return;
      }
      stage.whenComplete(
          (result, error) -> {
            if (error != null) {
              reject(id, error);
            } else {
              resolve(id, result);
            }
          });
    };
  }

  private void resolve(String id, @Nullable String result) {
    returnResult(id, 0, result == null ? "null" : WebviewUtil.forceSafeChars(result));
  }

  /**
   * Rejects a call: with the JSON of a {@link WebviewBindingException}, otherwise with the logged
   * stack trace.
   *
   * @param id the id of the call the page awaits
   * @param error the failure; a {@link WebviewBindingException} is passed on as its JSON message
   */
  private void reject(String id, Throwable error) {
    var cause = error;
    while ((cause instanceof CompletionException || cause instanceof ExecutionException)
        && cause.getCause() != null) {
      cause = cause.getCause();
    }
    if (cause instanceof final WebviewBindingException rejection) {
      returnResult(id, 1, WebviewUtil.forceSafeChars(rejection.json()));
      return;
    }
    final var stack = WebviewUtil.getExceptionStack(cause);
    log.log(ERROR, stack);
    returnResult(id, 1, "\"" + WebviewUtil.jsonEscape(stack) + "\"");
  }

  private static String wrapInitScript(String script, boolean allowNestedAccess) {
    return String.format(
        """
        (() => {
        try {
        if (window.top == window.self || %b) {
        %s
        }
        } catch (e) {
        console.error('[Webview]', 'An error occurred whilst evaluating init script:', %s, e);
        }
        })();""",
        allowNestedAccess, script, '"' + WebviewUtil.jsonEscape(script) + '"');
  }

  private static String wrapEval(String script) {
    return String.format(
        """
        try {
        %s
        } catch (e) {
        console.error('[Webview]', 'An error occurred whilst evaluating script:', %s, e);
        }""",
        script, '"' + WebviewUtil.jsonEscape(script) + '"');
  }

  /**
   * Builds the JS bridge, injected as a user script at document-start on every page load. It runs
   * in strict mode inside a self-executing function and leaves one global behind, {@code
   * window.__webview__}.
   *
   * <p>Every bound {@code window.xxx()} ends up in {@code call()}, which mints a random id, parks
   * {@code {resolve, reject}} in {@code _promises} under it, posts {@code {id, method, params}} to
   * the native side and hands the caller a Promise. Java runs the {@link WebviewBinding} and comes
   * back through {@link #returnResult}, which evals {@code onReply(id, status, result)} to settle
   * that Promise: resolved on status 0, rejected otherwise. Malformed JSON from Java rejects
   * rather than passing through unnoticed.
   *
   * <p>{@code onBind} and {@code onUnbind} add and remove those {@code window} properties for
   * {@link #bind} / {@link #unbind} calls made after the page has loaded. Bindings registered
   * before the first load arrive instead through {@link #buildBindScript}, a second document-start
   * script injected after this one.
   *
   * @param postFn a JS function expression (not a statement) posting one string message to the
   *     native side, e.g. {@code "function(message){return
   *     window.webkit.messageHandlers.__webview__.postMessage(message);}"}
   * @return the bridge script, ready to inject
   */
  private static String buildInitScript(String postFn) {
    return String.format(
        """
        (function() {
          'use strict';
          function generateId() {
            var crypto = window.crypto || window.msCrypto;
            var bytes = new Uint8Array(16);
            crypto.getRandomValues(bytes);
            return Array.prototype.slice.call(bytes).map(function(n) {
              var s = n.toString(16);
              return ((s.length %% 2) == 1 ? '0' : '') + s;
            }).join('');
          }
          var Webview = (function() {
            var _promises = {};
            function Webview_() {}
            Webview_.prototype.post = function(message) {
              return (%s)(message);
            };
            Webview_.prototype.call = function(method) {
              var _id = generateId();
              var _params = Array.prototype.slice.call(arguments, 1);
              var promise = new Promise(function(resolve, reject) {
                _promises[_id] = { resolve, reject };
              });
              this.post(JSON.stringify({ id: _id, method: method, params: _params }));
              return promise;
            };
            Webview_.prototype.onReply = function(id, status, result) {
              var promise = _promises[id];
              if (!promise) {
                return;
              }
              delete _promises[id];
              if (result !== undefined) {
                try {
                  result = JSON.parse(result);
                } catch (e) {
                  promise.reject(new Error('Failed to parse binding result as JSON'));
                  return;
                }
              }
              if (status === 0) {
                promise.resolve(result);
              } else {
                promise.reject(result);
              }
            };
            Webview_.prototype.onBind = function(name) {
              if (window.hasOwnProperty(name)) {
                throw new Error('Property "' + name + '" already exists');
              }
              window[name] = (function() {
                var params = [name].concat(Array.prototype.slice.call(arguments));
                return Webview_.prototype.call.apply(this, params);
              }).bind(this);
            };
            Webview_.prototype.onUnbind = function(name) {
              if (!window.hasOwnProperty(name)) {
                throw new Error('Property "' + name + '" does not exist');
              }
              delete window[name];
            };
            return Webview_;
          })();
          window.__webview__ = new Webview();
        })()
        """,
        postFn);
  }

  /** Builds the script that declares one function per binding. */
  private String buildBindScript() {
    final var sb = new StringBuilder("(function() {'use strict';  var methods = [");
    var first = true;
    for (final String name : bindings.keySet()) {
      if (!first) {
        sb.append(", ");
      }
      sb.append(jsonEscape(name));
      first = false;
    }
    sb.append("];\n  methods.forEach(function(n) { window.__webview__.onBind(n); });\n})()");
    return sb.toString();
  }

  /** Escapes a string for use inside a JSON string literal. */
  static String jsonEscape(String s) {
    return "\"" + WebviewUtil.jsonEscape(s) + "\"";
  }

  /**
   * Reads a top-level string or number value from a flat JSON object.
   *
   * @param json the raw message the page posted
   */
  static String jsonGet(String json, String key) {
    final var needle = "\"" + key + "\"";
    final var ki = json.indexOf(needle);
    if (ki < 0) {
      return "";
    }
    final var colon = json.indexOf(':', ki + needle.length());
    if (colon < 0) {
      return "";
    }
    var vi = colon + 1;
    while (vi < json.length() && json.charAt(vi) == ' ') {
      vi++;
    }
    if (vi >= json.length()) {
      return "";
    }
    final var first = json.charAt(vi);
    if (first == '"') {
      var end = vi + 1;
      while (end < json.length()) {
        final var c = json.charAt(end);
        if (c == '\\') {
          end += 2;
          continue;
        }
        if (c == '"') {
          break;
        }
        end++;
      }
      return json.substring(vi + 1, Math.min(end, json.length()));
    }
    if (first == '[' || first == '{') {
      final var close = first == '[' ? ']' : '}';
      int depth = 1, i = vi + 1;
      var inStr = false;
      while (i < json.length() && depth > 0) {
        final var c = json.charAt(i);
        if (!inStr && c == '"') {
          inStr = true;
        } else if (inStr && c == '\\') {
          i++;
        } else if (inStr && c == '"') {
          inStr = false;
        } else if (!inStr && c == first) {
          depth++;
        } else if (!inStr && c == close) {
          // Brackets inside string values must not count, or a "]" in an argument cuts the array.
          depth--;
        }
        i++;
      }
      return json.substring(vi, Math.min(i, json.length()));
    }
    var end = vi;
    while (end < json.length() && json.charAt(end) != ',' && json.charAt(end) != '}') end++;
    return json.substring(vi, end).trim();
  }
}
