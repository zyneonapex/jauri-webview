package io.avaje.webview;

import java.lang.foreign.MemorySegment;

import io.avaje.webview.Webview.Builder;
import io.avaje.webview.linux.GtkWebView;
import io.avaje.webview.macos.CocoaWebView;
import io.avaje.webview.windows.Win32WebView;
import org.jspecify.annotations.NonNull;

final class WebviewBuilder implements Builder {

  private String title;
  private boolean enableDeveloperTools;
  /** Whether the JavaScript console is forwarded to the Java logger. */
  private boolean redirectConsole = false;
  private int width = 800;
  private int height = 600;
  private String html;
  private String url;
  private String userAgent;
  private boolean contentProtection;
  /** Whether the title bar is removed. */
  private boolean borderless;
  private DragRegionMode dragRegionMode = DragRegionMode.INHERIT_EXCEPT_CONTROLS;
  private boolean fileNavigation;
  private boolean contextMenu = true;
  private boolean browserShortcuts = true;
  private String applicationId;
  private PermissionHandler permissionHandler;
  private DownloadHandler downloadHandler;
  private boolean followSystemTheme;
  private boolean titleBarOverlay;
  private String rememberId;
  private TitleBar titleBar = TitleBar.SYSTEM;
  private CornerStyle cornerStyle = CornerStyle.DEFAULT;
  private int backgroundColor = -1;
  /** Whether a borderless window keeps its native outline. */
  private boolean outline;
  private MemorySegment parent = MemorySegment.NULL;
  /** Zooms the window. */
  private boolean maximize;
  /** Toggles fullscreen. */
  private boolean fullscreen;
  private boolean resizable = true;
  private boolean maximizable = true;
  /** Whether the parent follows the child while it is dragged. */
  private boolean moveParentWithChild;
  /** Whether the window background is see-through. */
  private boolean transparent;
  /** The material behind the page, never {@code null}. */
  private Backdrop backdrop = Backdrop.NONE;
  /** The choices after {@link #backdrop}, in order. */
  private Backdrop[] backdropFallbacks = new Backdrop[0];
  /** Whether the window is built transparent: asked for, or needed by a backdrop. */
  private boolean transparentWindow;
  private boolean showOnFirstLoad = true;
  private int minWidth, minHeight, maxWidth, maxHeight = -1;
  /** The custom scheme served by {@link #assetHandler}, or {@code null} without app scheme. */
  private String assetScheme;
  private java.nio.file.Path dataDirectory;
  /** Serves requests of {@link #assetScheme}, or {@code null}. */
  private WebviewAssetHandler assetHandler;

  /** Not instantiable by users, use the builder. */
  WebviewBuilder() {}

  @Override
  public WebviewBuilder title(String title) {
    this.title = title;
    return this;
  }

  @Override
  public WebviewBuilder enableDeveloperTools(boolean enableDeveloperTools) {
    this.enableDeveloperTools = enableDeveloperTools;
    return this;
  }

  @Override
  public WebviewBuilder redirectConsole(boolean redirectConsole) {
    this.redirectConsole = redirectConsole;
    return this;
  }

  @Override
  public WebviewBuilder windowPointer(MemorySegment windowPointer) {
    return this;
  }

  @Override
  public WebviewBuilder width(int width) {
    this.width = width;
    return this;
  }

  @Override
  public WebviewBuilder height(int height) {
    this.height = height;
    return this;
  }

  @Override
  public WebviewBuilder html(String html) {
    this.html = html;
    return this;
  }

  @Override
  public WebviewBuilder navigate(String url) {
    this.url = url;
    return this;
  }

  @Override
  public WebviewBuilder userAgent(String userAgent) {
    this.userAgent = userAgent;
    return this;
  }

  @Override
  public WebviewBuilder contentProtection(boolean contentProtection) {
    this.contentProtection = contentProtection;
    return this;
  }

  @Override
  public WebviewBuilder titleBar(@NonNull TitleBar titleBar) {
    this.titleBar = java.util.Objects.requireNonNull(titleBar, "titleBar");
    return this;
  }

  @Override
  public WebviewBuilder titleBarOverlay(boolean overlay) {
    this.titleBarOverlay = overlay;
    return this;
  }

  @Override
  public WebviewBuilder backgroundColor(int rgb) {
    this.backgroundColor = rgb & 0xFFFFFF;
    return this;
  }

  @Override
  public WebviewBuilder cornerStyle(@NonNull CornerStyle cornerStyle) {
    this.cornerStyle = java.util.Objects.requireNonNull(cornerStyle, "cornerStyle");
    return this;
  }

  @Override
  public WebviewBuilder rememberWindow(boolean remember) {
    this.rememberId = remember ? "main" : null;
    return this;
  }

  @Override
  public WebviewBuilder rememberWindow(@NonNull String id) {
    java.util.Objects.requireNonNull(id, "id");
    this.rememberId = id;
    return this;
  }

  @Override
  public WebviewBuilder followSystemTheme(boolean follow) {
    this.followSystemTheme = follow;
    return this;
  }

  @Override
  public WebviewBuilder onPermission(@NonNull PermissionHandler handler) {
    this.permissionHandler = java.util.Objects.requireNonNull(handler, "handler");
    return this;
  }

  @Override
  public WebviewBuilder onDownload(@NonNull DownloadHandler handler) {
    this.downloadHandler = java.util.Objects.requireNonNull(handler, "handler");
    return this;
  }

  @Override
  public WebviewBuilder contextMenu(boolean enabled) {
    this.contextMenu = enabled;
    return this;
  }

  @Override
  public WebviewBuilder browserShortcuts(boolean enabled) {
    this.browserShortcuts = enabled;
    return this;
  }

  @Override
  public WebviewBuilder applicationId(@NonNull String id) {
    this.applicationId = java.util.Objects.requireNonNull(id, "id");
    return this;
  }

  @Override
  public WebviewBuilder fileNavigation(boolean allow) {
    this.fileNavigation = allow;
    return this;
  }

  @Override
  public WebviewBuilder dragRegionMode(@NonNull DragRegionMode mode) {
    this.dragRegionMode = java.util.Objects.requireNonNull(mode, "mode");
    return this;
  }

  @Override
  public WebviewBuilder borderless(boolean borderless) {
    this.borderless = borderless;
    return this;
  }

  @Override
  public WebviewBuilder borderless(boolean borderless, boolean outline) {
    this.borderless = borderless;
    this.outline = outline;
    return this;
  }

  @Override
  public WebviewBuilder parent(Webview parent) {
    this.parent = parent.nativeWindowPointer();
    return this;
  }

  @Override
  public WebviewBuilder parent(Webview parent, boolean moveParentWithChild) {
    this.parent = parent.nativeWindowPointer();
    this.moveParentWithChild = moveParentWithChild;
    return this;
  }

  @Override
  public WebviewBuilder maximize(boolean maximize) {
    this.maximize = maximize;
    return this;
  }

  @Override
  public WebviewBuilder fullscreen(boolean fullscreen) {
    this.fullscreen = fullscreen;
    return this;
  }

  @Override
  public WebviewBuilder maximizable(boolean maximizable) {
    this.maximizable = maximizable;
    return this;
  }

  @Override
  public WebviewBuilder minSize(int width, int height) {
    this.minWidth = width;
    this.minHeight = height;
    return this;
  }

  @Override
  public WebviewBuilder maxSize(int width, int height) {
    this.maxWidth = width;
    this.maxHeight = height;
    return this;
  }

  @Override
  public WebviewBuilder resizable(boolean resizable) {
    this.resizable = resizable;
    return this;
  }

  @Override
  public WebviewBuilder transparent(boolean transparent) {
    this.transparent = transparent;
    return this;
  }

  @Override
  public WebviewBuilder backdrop(Backdrop first, Backdrop... fallbacks) {
    this.backdrop = java.util.Objects.requireNonNull(first, "backdrop");
    this.backdropFallbacks = fallbacks.clone();
    return this;
  }

  @Override
  public WebviewBuilder assets(String scheme, WebviewAssetHandler handler) {
    final var checked = WebviewUtil.checkScheme(scheme);
    if (!WebviewUtil.assetsSupported()) {
      throw new UnsupportedOperationException("App schemes are not supported on this platform");
    }
    this.assetScheme = checked;
    this.assetHandler = java.util.Objects.requireNonNull(handler, "handler");
    return this;
  }

  @Override
  public WebviewBuilder dataDirectory(java.nio.file.Path directory) {
    this.dataDirectory = directory == null ? null : directory.toAbsolutePath().normalize();
    return this;
  }

  @Override
  public WebviewBuilder showOnFirstLoad(boolean showOnFirstLoad) {
    this.showOnFirstLoad = showOnFirstLoad;
    return this;
  }

  @Override
  public Webview build() {
    // A backdrop needs a see-through page. Only where the system draws it though, or a window
    // without material would show the desktop through the page.
    final var material = WebviewUtil.pickBackdrop(backdrop, backdropFallbacks);
    transparentWindow = transparent || material != Backdrop.NONE;
    final WebviewBase view;
    // the platform constructors set up the drag script, before any field could be set
    WebviewBase.BUILDING_DRAG_MODE.set(dragRegionMode);
    WebviewBase.BUILDING_FILE_NAVIGATION.set(fileNavigation);
    try {
      if (applicationId != null && System.getProperty("os.name", "").toLowerCase().contains("linux")) {
        GtkWebView.setApplicationId(applicationId);
      }
      view = createForPlatform();
    } finally {
      WebviewBase.BUILDING_DRAG_MODE.remove();
      WebviewBase.BUILDING_FILE_NAVIGATION.remove();
    }
    view.developerTools = enableDeveloperTools;
    view.explicitTransparent = transparent;
    if (assetHandler != null) {
      view.registerAssets(assetScheme, assetHandler);
    }
    if (!showOnFirstLoad) {
      // Recorded before the first load is queued, so that load never reveals the window.
      view.hideWindow();
    }
    view.followSystemTheme = followSystemTheme;
    view.titleBarOverlay = titleBarOverlay;
    if (titleBarOverlay) {
      view.setTitleBarOverlay(true);
    }
    if (!TitleBar.SYSTEM.equals(titleBar)) {
      view.setTitleBar(titleBar);
    }
    if (cornerStyle != CornerStyle.DEFAULT) {
      view.setCornerStyle(cornerStyle);
    }
    if (backgroundColor >= 0) {
      view.setBackgroundColor(backgroundColor);
    }
    if (!contextMenu) {
      view.setContextMenuEnabled(false);
    }
    if (!browserShortcuts) {
      view.setBrowserShortcutsEnabled(false);
    }
    view.permissionHandler = permissionHandler;
    view.downloadHandler = downloadHandler;
    if (downloadHandler != null) {
      view.downloadHandlerChanged();
    }
    if (backdrop != Backdrop.NONE) {
      view.setBackdrop(backdrop, backdropFallbacks);
    }
    if (title != null) {
      view.setTitle(title);
    }
    if (userAgent != null) {
      view.setUserAgent(userAgent);
    }
    if (contentProtection) {
      view.setContentProtection(true);
    }
    if (url != null) {
      view.navigate(url);
    } else if (html != null) {
      view.setHTML(html);
    } else {
      view.navigate("about:blank");
    }
    final var restored = rememberId != null && view.restoreWindowState(rememberId, dataDirectory, resizable);
    if (fullscreen) {
      view.fullscreen();
    } else if (maximize && !restored) {
      view.maximizeWindow();
    }
    if (!resizable) {
      view.setFixedSize(width, height);
    } else {
      if (!maximizable) {
        view.disableMaximize();
      }
      if (minWidth > 0) {
        view.setMinSize(minWidth, minHeight);
      }
      if (maxWidth > 0) {
        view.setMaxSize(maxWidth, maxHeight);
      }
    }
    if (rememberId != null) {
      view.rememberWindowOnClose(rememberId, dataDirectory);
    }
    return view;
  }

  private WebviewBase createForPlatform() {
    final var os = System.getProperty("os.name", "").toLowerCase();
    if (os.contains("win")) {
      return new Win32WebView(
          enableDeveloperTools,
          redirectConsole,
          width,
          height,
          borderless,
          outline,
          transparentWindow,
          parent,
          moveParentWithChild,
          dataDirectory);
    }
    if (os.contains("mac")) {
      return new CocoaWebView(
          enableDeveloperTools,
          redirectConsole,
          width,
          height,
          borderless,
          outline,
          transparentWindow,
          parent,
          moveParentWithChild,
          assetScheme,
          assetHandler);
    }
    if (os.contains("linux")) {
      return new GtkWebView(
          enableDeveloperTools,
          redirectConsole,
          width,
          height,
          borderless,
          outline,
          transparentWindow,
          parent,
          moveParentWithChild,
          dataDirectory);
    }
    throw new UnsupportedOperationException(
        "Unsupported platform: " + System.getProperty("os.name"));
  }
}
