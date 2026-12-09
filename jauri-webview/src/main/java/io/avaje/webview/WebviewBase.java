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

  /** Script that makes elements with {@code -webkit-app-region: drag} move the window. */
  private static final String APP_REGION_DRAG_JS =
      """
      (function() {
        'use strict';
        document.addEventListener('mousedown', function(e) {
          if (e.button !== 0) {
            return;
          }
          var el = e.target;
          while (el instanceof HTMLElement) {
            var r = window.getComputedStyle(el).getPropertyValue('-webkit-app-region');
            if (r === 'no-drag') {
              return;
            }
            if (r === 'drag') {
              e.preventDefault();
              __avaje_wv_drag__();
              return;
            }
            el = el.parentElement;
          }
        });
      })();
      """;

  /** Whether the JavaScript console is forwarded to the Java logger. */
  private final boolean redirectConsole;
  /** Whether the title bar is removed. */
  protected final boolean borderless;
  /** Whether a borderless window keeps its native outline. */
  protected final boolean outline;
  /** Whether the window background is see-through. */
  protected final boolean transparent;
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
    if (borderless && this instanceof Win32WebView) {
      setupAppRegionDrag();
    }
  }

  private void setupAppRegionDrag() {
    bind(
        "__avaje_wv_drag__",
        _ -> {
          startWindowDragImpl();
          return "null";
        });
    addUserScriptInternal(APP_REGION_DRAG_JS);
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
          setHtmlImpl(html != null ? html : "");
        });
  }

  @Override
  public void navigate(@Nullable String url) {
    dispatchImpl(
        () -> {
          syncBindScript();
          navigateImpl(url == null ? "about:blank" : url);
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
  public void bind(@NonNull String name, @NonNull WebviewBinding handler) {
    register(name, adapt(handler));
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
  public abstract Webview unminimizeWindow();

  @Override
  public abstract boolean isMinimized();

  @Override
  public abstract Webview showWindow();

  @Override
  public abstract Webview hideWindow();

  @Override
  public abstract boolean isHidden();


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

  /**
   * Sets the window title.
   *
   * @param title the window title
   */
  protected abstract void setTitleImpl(String title);

  /**
   * Resizes the window.
   *
   * @param width the width in pixels
   * @param height the height in pixels
   */
  protected abstract void setSizeImpl(int width, int height);

  /**
   * Sets the minimum size the user can resize to.
   *
   * @param width the width in pixels
   * @param height the height in pixels
   */
  protected abstract void setMinSizeImpl(int width, int height);

  /**
   * Sets the maximum size the user can resize to.
   *
   * @param width the width in pixels
   * @param height the height in pixels
   */
  protected abstract void setMaxSizeImpl(int width, int height);

  /**
   * Fixes the window to one size.
   *
   * @param width the width in pixels
   * @param height the height in pixels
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

  /**
   * Runs a script in the page; always called on the UI thread.
   *
   * @param js the script source
   */
  protected abstract void evalImpl(String js);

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
    nativeRemoveAllUserScripts();
    for (final String s : userScripts) nativeAddUserScript(s);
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
