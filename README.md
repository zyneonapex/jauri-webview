![Supported JVM Versions](https://img.shields.io/badge/JVM-25+-brightgreen.svg?style=for-the-badge&logo=openjdk)
[![Platforms](https://img.shields.io/badge/Windows_%C2%B7_Linux_%C2%B7_macOS-white.svg?style=for-the-badge)](#platform-requirements)

- - -

# jauri-webview

by **Zyneon Apex**, a **Zyneon Studios** division

[![Discord](https://img.shields.io/badge/Discord_Server-7289da?style=for-the-badge&logo=discord&logoColor=%23FFFFFF)](https://discord.com/invite/Q2AEWfesZW)
[![JavaDoc](https://img.shields.io/badge/JavaDoc-white?style=for-the-badge)](https://zyneonapex.github.io/jauri-webview/)

[![MIT License](https://img.shields.io/badge/License-MIT-green.svg)](https://github.com/zyneonapex/jauri-webview/blob/main/LICENSE)
[![Maven version](https://maven.zyneonstudios.com/api/badge/latest/snapshots/com/zyneonstudios/apex/jauri-webview?name=Zyneon%20Maven&color=purple)](https://maven.zyneonstudios.com/#/snapshots/com/zyneonstudios/apex/jauri-webview)

- - -

Jauri Webview wraps the native webview of the platform (WebView2, WebKitGTK, WKWebView) in a small, modern Java
API, so you can build desktop apps with web technology without shipping a browser.

It is pure **Java 25**: the native libraries are called directly through the **Foreign Function & Memory API**, there is
no JNI, no JNA and no native binary to bundle. Apart from the annotations of JSpecify there are no dependencies.

```java
try (Webview webview = Webview.builder().title("Hello").html("<h1>Hello World</h1>").build()) {
    webview.run();
}
```

> [!NOTE]
> Jauri Webview is a fork of [avaje-webview](https://github.com/avaje/avaje-webview) (itself a fork of
> [webview_java](https://github.com/webview/webview_java)). [What is different](#what-is-different-from-avaje-webview)
> lists what we added. The Java package is still `io.avaje.webview`, so migrating is a change of the dependency only.

## Documentation

- **[JavaDoc](https://zyneonapex.github.io/jauri-webview/)**: the complete API, built on every `mvn package` / `mvn deploy`
  into the [`docs/`](docs) folder and served by GitHub Pages.
- **This README**: guides with examples for every feature.
- **[`examples/`](examples)**: small runnable apps (hello world, borderless and transparent windows, the "Backdrop Lab" for Mica and macOS vibrancy, the "Window Lab" for title bar colors, themes, file dialogs and remembered windows, child windows, two way
  communication, a Vue todo app, an htmx app).
- **[NEX App](https://github.com/nerotvlive/nex-app)**: a real application on Jauri Webview, with all backend calls on one
  `bindAsync` bridge and the frontend served from the app scheme, without any HTTP server.

## Platform requirements

| Platform | Engine | Requirement |
|----------|--------|-------------|
| **Windows** | WebView2 (Edge) | Microsoft Edge, which is pre-installed on Windows 10 and 11 |
| **Linux** | WebKitGTK 6.0 | `libgtk-4`, `libwebkitgtk-6.0`, `libjavascriptcoregtk-6.0` |
| **macOS** | WKWebView | Built into macOS |

Linux install example for Arch and Debian based distros:

```sh
sudo pacman -S gtk4 webkit2gtk-4.1 webkitgtk-6.0 --needed
```

```sh
sudo apt-get install libgtk-4-1 libwebkitgtk-6.0-4 libjavascriptcoregtk-6.0-1
```

With the NVIDIA driver loaded (X11 and Wayland) the library sets `WEBKIT_DISABLE_DMABUF_RENDERER=1` before GTK
starts, because WebKitGTK's DMABuf renderer can crash there; on Wayland it also sets `__NV_DISABLE_EXPLICIT_SYNC=1`.
A variable that is already set (for example `WEBKIT_DISABLE_DMABUF_RENDERER=0`) is left alone.

## Installation

The artifacts are in the Maven repository of Zyneon Studios.

**Maven**

```xml
<repository>
    <id>zyneonapex</id>
    <name>Zyneon Apex Maven repository</name>
    <url>https://maven.zyneonstudios.com/snapshots</url>
</repository>

<dependency>
    <groupId>com.zyneonstudios.apex</groupId>
    <artifactId>jauri-webview</artifactId>
    <version>0.45</version>
</dependency>
```

**Gradle (Kotlin DSL)**

```kotlin
repositories {
    maven("https://maven.zyneonstudios.com/snapshots")
}

dependencies {
    implementation("com.zyneonstudios.apex:jauri-webview:0.45")
}
```

### JVM flags

FFM needs permission to call native code, and on **macOS** the first webview has to be created on the OS main thread:

```sh
java --enable-native-access=ALL-UNNAMED -XstartOnFirstThread -jar myapp.jar
```

`-XstartOnFirstThread` is only needed on macOS. With the module path use `--enable-native-access=io.avaje.webview`.

## Quick start

```java
Webview webview = Webview.builder()
    .enableDeveloperTools(true)
    .title("My App")
    .html("<h1>Hello World</h1>")
    .build();

webview.run(); // blocks until the window is closed
```

Or load a page:

```java
Webview webview = Webview.builder()
    .title("My App")
    .navigate("https://zyneonstudios.com")
    .build();

webview.run();
```

## Window options

### Window Properties

```java
Webview webview = Webview.builder()
    .title("Configurable Window")
    .width(1200)
    .height(800)
    .enableDeveloperTools(true) // Enable right-click > Inspect
    .resizable(false)           // Lock to width/height, no user resize
    .maximizable(false)         // Hide/disable the maximize button (ignored on Linux)
    .maximize(true)             // Start maximized (ignored if fullscreen(true))
    .fullscreen(true)           // Start fullscreen, takes precedence over maximize
    .minSize(600, 400)          // Minimum size the user can resize to
    .maxSize(1920, 1080)        // Maximum size the user can resize to
    .build();

// Set window constraints after creation
webview.setMinSize(600, 400);
webview.setMaxSize(1920, 1080);

// Or lock to a fixed size
webview.setFixedSize(800, 600);

// Maximize or fullscreen
webview.maximizeWindow();
webview.fullscreen();

// Dark mode
webview.setDarkAppearance(true);
```

### Borderless Windows

```java
Webview webview = Webview.builder()
    .borderless(true) // No title bar, borders, or minimize/maximize/close buttons
    .build();
```

Combine with `webview.startWindowDrag()` to implement a custom draggable title bar, since a
borderless window has no native title bar for the user to grab.

Keep the native outline (drop shadow and thin border) while still removing the title bar:

```java
Webview webview = Webview.builder()
    .borderless(true, true) // outline=true keeps the native border/shadow
    .build();
```

- **Windows**: only the title bar area is removed; left/right/bottom borders and the DWM shadow remain.
- **macOS**: uses a transparent, hidden title bar so the window shadow/border are retained.
- **Linux**: the outline flag has no effect.

### Custom Title Bar (drag regions and window buttons)

A borderless window brings its own title bar. Mark it the way Electron or Tauri do, whichever you know:

```html
<header data-webview-drag>              <!-- or data-jauri-drag-region, data-tauri-drag-region, or style="-webkit-app-region: drag" -->
  <span>My app</span>
  <button data-webview-no-drag onclick="jauri.window.minimize()">_</button>
  <button data-webview-no-drag onclick="jauri.window.toggleMaximize()">[]</button>
  <button data-webview-no-drag onclick="jauri.window.close()">x</button>
</header>
```

Dragging the marked area moves the window, a double click toggles maximize. `data-webview-no-drag` (or `-webkit-app-region:
no-drag`) cuts a hole into it for the buttons. `window.jauri.window` has `minimize`, `maximize`, `unmaximize`,
`toggleMaximize`, `isMaximized` (returns a promise), `close` and `startDrag`. It exists in borderless windows.

Which elements of a marked area drag is set with `.dragRegionMode(...)`:

| Mode | Behavior |
| --- | --- |
| `STRICT` | Only the marked element itself drags, like Tauri. Its children (buttons, text in a `<span>`) do not. |
| `INHERIT` | The marked element and everything inside it drags; buttons need `data-webview-no-drag`. |
| `INHERIT_EXCEPT_CONTROLS` (default) | Like `INHERIT`, but `button`, `a[href]`, `input`, `select`, `textarea`, `label`, `summary`, `role="button"` and editable content never drag. |

`-webkit-app-region: drag` always covers the children, as in Electron. With the default, text and empty space of
a marked bar drag while buttons, links and inputs in it stay clickable; use `STRICT` for the exact Tauri behavior.

#### Maximize, restore and other window states

```java
webview.onMaximized(() -> ...);       // the window became maximized
webview.onUnmaximized(() -> ...);     // it stopped being maximized, whoever did it
webview.onWindowState(state -> ...);  // NORMAL, MAXIMIZED, MINIMIZED, FULLSCREEN
WindowState now = webview.getWindowState();
```

A borderless page hears it too, to switch the icon of its own maximize button:

```js
jauri.window.onMaximizeChange(maximized => ...);   // returns a function that stops listening
jauri.window.onStateChange(state => ...);          // 'normal', 'maximized', 'minimized', 'fullscreen'
```

or without any script, because `<html>` carries `data-window-maximized="true|false"` and `data-window-state`:

```css
html[data-window-maximized="true"] .icon-maximize { display: none; }
html[data-window-maximized="false"] .icon-restore { display: none; }
```

Minimizing a maximized window is not an unmaximize, so the icon stays.

### Page Errors

```java
webview.onLoadFailed(f -> showOwnErrorPage(f.url(), f.description()));  // unreachable server, bad certificate, ...
webview.onCrashed(reason -> webview.navigate(url));                      // the rendering process died, load again
```

A navigation that you cancelled in `onNavigate` is no failure.

### Dropped Files

A file dropped on the page does nothing by default, so a stray `.html` never replaces your app. Your own
`drop` handlers in the page keep working. To get the paths of dropped files, listen:

```java
webview.onFileDrop(drop -> open(drop.paths()));   // Windows: with paths, see Webview.isFileDropSupported()
```

Registering the listener is what turns it on. To bring back the behavior of a browser, use
`.fileNavigation(true)` on the builder.

Prefer the real buttons of the system? On Windows a borderless window can show them over the top right corner, like
Electron's `titleBarOverlay`. They look like every other window, follow the theme, and the maximize button shows the snap
layouts of Windows 11. Off by default; a borderless window has no system buttons unless you ask for them:

```java
Webview webview = Webview.builder()
    .borderless(true)
    .backdrop(Backdrop.AUTO)
    .titleBarOverlay(true)
    .build();
```

```css
header { padding-right: var(--webview-controls-width, 0px); } /* keep the corner free */
```


### Background Color

The color behind the page, shown while it loads and wherever the page paints no background of its own, so a dark app does
not flash white:

```java
Webview webview = Webview.builder()
    .backgroundColor(0x1E1E2E)      // 0xRRGGBB
    .html("<h1>Dark</h1>")
    .build();

webview.setBackgroundColor(0x181825); // later, from any thread
```

Not set by default (the system color, white on Windows and Linux). It has no effect while the window is
[transparent](#transparent-windows) or shows a [backdrop](#system-backdrops-mica-acrylic-macos-vibrancy), and comes back when
the backdrop is switched to `Backdrop.NONE`. A page that sets its own `background` covers it.

### Transparent Windows

```java
Webview webview = Webview.builder()
    .borderless(true)
    .transparent(true) // Window background is see-through wherever the page doesn't paint
    .html("<body style='background:transparent'>...</body>")
    .build();
```

Combine with a page that only paints part of its area (e.g. `background: transparent` plus a
`backdrop-filter: blur(...)` card) to get a native-looking translucent window. Usually paired with
`borderless(true)` so there's no opaque title bar left behind.

### System Backdrops (Mica, Acrylic, macOS vibrancy)

A backdrop is a material the system draws behind the page, like Mica on Windows 11 or vibrancy on macOS. Pick it with
the [`Backdrop`](https://zyneonapex.github.io/jauri-webview/io/avaje/webview/Backdrop.html) enum:

```java
Webview webview = Webview.builder()
    .backdrop(Backdrop.AUTO)   // the best material of the platform, a plain window elsewhere
    .html("<body>...</body>")  // html and body stay transparent, see below
    .build();

webview.setBackdrop(Backdrop.ACRYLIC); // change it at runtime, from any thread
webview.setBackdrop(Backdrop.NONE);    // and take it away again
```

| Value | Platform | Result |
|-------|----------|--------|
| `NONE` | all | no material (default) |
| `AUTO` | all | the best material of the platform: Mica on Windows 11, window vibrancy on macOS, nothing elsewhere |
| `MICA` | Windows 11 | subtle wallpaper tint, for the main window |
| `MICA_ALT` | Windows 11 22H2+ | stronger tint, as behind tabbed title bars |
| `ACRYLIC` | Windows 11 22H2+ | blurred and frosted, for flyouts and menus |
| `SIDEBAR` | macOS | source list and sidebar material, as in Finder |
| `WINDOW_BACKGROUND` | macOS | ordinary window background, the macOS counterpart of Mica |
| `UNDER_WINDOW` | macOS | a stronger blur of what is behind the window |
| `HUD` | macOS | dark, translucent heads-up displays |
| `POPOVER` | macOS | the material of popovers |

**One call for every system.** Name the materials of several platforms in a row, the first one the system supports
wins. Where none is available the window simply stays a normal one:

```java
Webview.builder().backdrop(Backdrop.MICA_ALT, Backdrop.MICA, Backdrop.WINDOW_BACKGROUND); // Windows, then macOS
```

Or use `Webview.platform()` (`WINDOWS`, `MACOS`, `LINUX`) and `Webview.isBackdropSupported(...)` to decide yourself,
for example to switch off a material on one platform:

```java
var material = Webview.platform() == Platform.WINDOWS ? Backdrop.MICA : Backdrop.NONE;
```

**What a backdrop does for you**

- It makes the web view transparent by itself, you do **not** need `transparent(true)`. If both are set, the backdrop
  wins over `transparent(false)`.
- It only does so where the system really draws the material. `backdrop(MICA)` on macOS or Linux does not make the
  window transparent, and `backdrop(WINDOW_BACKGROUND)` does not on Windows (unless you set `transparent(true)`
  yourself, which keeps its own meaning: see-through, without a material).
- Where a single material is not available the library logs a warning and nothing else happens. A list, `AUTO` and
  `NONE` never warn.
- It works with the native title bar and with `borderless(true)` / `borderless(true, true)`.
- `setBackdrop(NONE)` gives the window and the page their solid background back.

**The page decides how it looks with the `data-backdrop` attribute.** While a material is shown `<html>` carries
`data-backdrop="mica"` (the constant in lower case, with hyphens: `mica-alt`, `window-background`, ...), and no
attribute without one. It follows `setBackdrop` at runtime, so one page can serve every system:

```css
html[data-backdrop] body { background: transparent; }       /* the material shows through */
html:not([data-backdrop]) body { background: Canvas; }       /* no material: an ordinary page */
```

| Platform | Mica / Mica Alt / Acrylic | macOS materials |
|----------|---------------------------|-----------------|
| Windows 11 22H2 and newer | yes | no |
| Windows 11 21H2 | `MICA` only | no |
| Windows 10 | no | no |
| macOS | no | yes (written, not yet verified on a Mac) |
| Linux | no | no (the compositor decides about blur) |

`NONE` and `AUTO` work everywhere. See the [`backdrop` example](examples/backdrop), the "Backdrop Lab", for a window
that shows every material and which of them your system draws.

### Title Bar Colors and Corners

On Windows 11 the native title bar can match your app. Everywhere else these calls do nothing, so you can leave them in:

```java
Webview webview = Webview.builder()
    .titleBar(TitleBar.of(0x1E1E2E, 0xCDD6F4).withBorder(0x313244)) // background, text, border as 0xRRGGBB
    .cornerStyle(CornerStyle.ROUND_SMALL)                            // DEFAULT, SQUARE, ROUND, ROUND_SMALL
    .build();

webview.setTitleBar(TitleBar.SYSTEM);               // back to the colors of the system
if (Webview.isTitleBarStyleSupported()) { /* Windows 11 */ }
```

### System Theme

`onThemeChanged` tells your app when the user switches between light and dark, the same way on every platform. `<html>`
gets `data-system-theme="light"` or `"dark"` for your CSS. Let the title bar follow along with one switch:

```java
Webview webview = Webview.builder()
    .followSystemTheme(true) // the title bar turns dark and light with the system, off by default
    .build();

webview.onThemeChanged(dark -> System.out.println(dark ? "dark" : "light"));
```

### Child Windows

```java
Webview parent = Webview.builder().title("Parent").build();

Webview child = Webview.builder()
    .title("Child")
    .parent(parent) // Blocks the parent's input until this window closes
    .build();
```

The parent window is disabled (blocked from mouse/keyboard input) as soon as the child is built,
and re-enabled automatically when the child closes.

Pass `true` as a second argument to `parent(...)` to keep the parent locked to the child's
position while dragging (Windows and macOS only currently):

```java
Webview child = Webview.builder()
    .parent(parent, true) // parent moves with the child when dragged
    .build();
```

### Set Window Icon

```java
// From file path
webview.setIcon(Path.of("icon.ico"));

// From classpath resource
webview.setIcon(getClass().getResource("/icon.ico").toURI());
```

> **Note:** GTK4 dropped support for arbitrary file-based window icons. On Linux, the app icon
> is set via the `.desktop` file and icon theme. `setIcon` is a no-op on Linux.

### Window State and Events

```java
webview.minimizeWindow();
webview.restoreWindow();      // also: unminimizeWindow()
webview.hideWindow();
webview.showWindow();
webview.focusWindow();
webview.exitFullscreen();

boolean minimized = webview.isMinimized();
boolean hidden = webview.isHidden();
boolean fullscreen = webview.isFullscreen();
WindowSize size = webview.getSize();
```

To keep the window hidden until you are ready (for example while a splash screen or the first page loads), pass
`showOnFirstLoad(false)` to the builder and call `showWindow()` later.

Listeners tell you what happens to the window:

```java
webview.onResize(size -> System.out.println("now " + size.width() + "x" + size.height()));
webview.onFocusChanged(focused -> System.out.println(focused ? "focused" : "unfocused"));
webview.onPageLoaded(url -> System.out.println("loaded " + url));
```

`onCloseRequested` lets you stop the user from closing the window, for example to ask about unsaved changes. Calling
`close()` yourself always works:

```java
webview.onCloseRequested(() -> !hasUnsavedChanges());
```

`onNavigate` runs before the page, or one of its iframes, goes somewhere else. Return `false` to stay. Navigations you start
with `navigate` or `setHTML` are not checked. Links that want a new window (`target="_blank"`, `window.open`) reach
`onNewWindow`; without a listener, web and mail links open in the default browser:

```java
webview.onNavigate(url -> {
  if (url.startsWith("app://localhost/")) {
    return true;
  }
  Webview.openExternal(URI.create(url)); // only http, https and mailto
  return false;
});
webview.onNewWindow(url -> System.out.println("page wanted a window for " + url));
```

### Remember the Window

Size, maximized state and, on Windows, the position come back the way the user left them:

```java
Webview webview = Webview.builder()
    .rememberWindow("main")                    // or rememberWindow(settings.rememberWindow()) to switch it with a setting
    .build();
```

The state is saved when the window closes, in `.jauri-webview/window-<id>.properties` in the data directory (or the home
directory of the user). Use another id for each window of the app. A saved position that is no longer on a screen is
ignored.

### File Dialogs

The dialogs of the system, as futures that complete when the user is done (empty means cancelled):

```java
webview.openFile("Pick a picture", FileFilter.of("Images", "png", "jpg"))
    .thenAccept(file -> file.ifPresent(path -> System.out.println("open " + path)));

webview.openFiles("Pick files");                                   // CompletableFuture<List<Path>>
webview.saveFile("Save report", "report.txt", FileFilter.of("Text", "txt")); // nothing is written
webview.pickFolder("Pick a folder");

// every dialog can start in a folder (ignored when it does not exist)
webview.openFile("Pick a picture", Path.of(System.getProperty("user.home")), FileFilter.of("Images", "png"));
webview.saveFile("Save report", startFolder, "report.txt", FileFilter.of("Text", "txt"));
webview.pickFolder("Pick a folder", startFolder);
```

Linux uses `GtkFileDialog` and needs GTK 4.10 or newer, Windows and macOS use the native dialogs (macOS: written, not
yet verified on a Mac).

### User Agent, Page URL and Content Protection

```java
Webview webview = Webview.builder()
    .userAgent("MyApp/1.0")          // or webview.setUserAgent(...)
    .contentProtection(true)         // hides the window from screenshots and screen sharing
    .build();

String url = webview.getPageUrl();
```

On Linux, WebKitGTK only accepts a user agent that follows RFC 7231: every product is `name` or `name/version`. A
value like `Zyneon/NEXApp/1.0 (LINUX)` has two slashes, so WebKitGTK silently keeps its own user agent (Windows and
macOS accept it). Write `Zyneon-NEXApp/1.0 (LINUX)` instead; jauri logs a warning on Linux when a value would be
ignored.

## Java-JavaScript Bridge

### Executing JavaScript from Java

```java
Webview webview = Webview.builder()
    .html("<html><body><h1 id='title'>Original</h1></body></html>")
    .build();

// Execute JavaScript in the webview
webview.eval("document.getElementById('title').textContent = 'Updated!';");

webview.run();
```

### Reading Values Back from JavaScript

`eval` doesn't return anything. Use `evalResult` when you need a value from the page; it returns the result as JSON, and
returned Promises are awaited:

```java
webview.evalResult("document.getElementById('name').value")
    .thenAccept(json -> System.out.println(json)); // "\"Ada\""
```

The future completes on the UI thread. On a background thread you may block on it with `get()` or `join()`. On the UI
thread, for example inside a `bind` callback, blocking would freeze the window, so those calls throw
`IllegalStateException`; use `thenAccept` there. A failing script completes it with a `JavaScriptException`.

### Calling Java from JavaScript

Bind Java functions as async `window` globals that return Promises:

```java
Webview webview = Webview.builder()
    .title("Java Bridge Example")
    .html("""
        <!DOCTYPE html>
        <html>
        <body>
           <button onclick="callJava()">Call Java</button>
           <div id="result"></div>
           <script>
               async function callJava() {
                   try {
                       const result = await greet('World');
                       document.getElementById('result').textContent = result;
                   } catch (error) {
                       console.error('Java error:', error);
                   }
               }
           </script>
        </body>
        </html>
    """)
    .build();

// Bind Java method to JavaScript — args arrive as a JSON array string
webview.bind("greet", (String jsonArgs) -> {
    return "\"Hello, " + jsonArgs + "!\""; // return value must be valid JSON
});

webview.run();
```

Binding callbacks receive arguments as a JSON array string and must return a valid JSON string.
The JavaScript side receives the return value as the resolved Promise value.

### Complex Data Exchange

```java
record User(String name, int age) {}
record UserRequest(String action, String userId) {}

Webview webview = Webview.builder()
    .html("""
        <script>
            async function getUser() {
                const user = await fetchUser({ action: 'get', userId: '123' });
                console.log(user.name, user.age);
            }
        </script>
    """)
    .build();

webview.bind("fetchUser", (String jsonArgs) -> {
    UserRequest request = Jsonb.instance().type(UserRequest.class).list().fromJson(jsonArgs).getFirst();
    User user = new User("Alice", 30);
    return Jsonb.instance().toJson(user);
});

webview.eval("getUser();");
webview.run();
```

### Asynchronous Bindings

`bind` runs on the UI thread, so a slow callback freezes the window. `bindAsync` returns a
`CompletionStage` instead: start the work elsewhere and the JavaScript Promise settles when the
stage completes, from any thread.

```java
ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

webview.bindAsync("loadReport", jsonArgs ->
    CompletableFuture.supplyAsync(() -> reportService.loadJson(jsonArgs), executor));
```

To reject the Promise with a value of your choice instead of a stack trace, throw (or complete the
stage with) a `WebviewBindingException`:

```java
throw new WebviewBindingException("{\"status\":404,\"message\":\"Not found\"}");
```

```js
try {
  await window.loadReport(42);
} catch (error) {
  console.log(error.status, error.message);
}
```

## App Scheme (no HTTP server)

Serve your frontend straight from Java, like `tauri://` in Tauri, without opening a port:

```java
Webview webview = Webview.builder()
    .assets("app", request -> {
        byte[] body = loadFromClasspath("static" + request.path());
        return body == null ? null : WebviewAsset.ok(mimeType(request.path()), body);
    })
    .build();

webview.navigate(Webview.assetOrigin("app") + "/index.html");
webview.run();
```

- `Webview.assetOrigin("app")` is `app://localhost` on Linux and macOS and `https://app.localhost` on
  Windows.
- Pages of the scheme are a secure context; `fetch` with relative URLs works, and response headers
  such as `Content-Security-Policy` apply.
- The handler runs on the UI thread; return `null` for `404`.
- Windows serves the scheme as the virtual host `https://<scheme>.localhost` through WebView2's
  `WebResourceRequested` event, because WebView2 only accepts real custom schemes when the
  environment is created.
- macOS registers a `WKURLSchemeHandler` on the configuration, which is why schemes can only be
  set on the builder.
- `Webview.assetsSupported()` tells whether the platform implements it (Linux, Windows and macOS
  do).

### Reload, Position, Zoom and Page Tools

Nothing here happens on its own, you call it when you want it.

```java
webview.reload();                       // reloads the page (a page set with setHTML is set again)
webview.setZoom(1.25);                  // page zoom, 1.0 is 100 %; getZoom() reads it back
webview.findInPage("text", false, false); // search the page; clearFind() removes the marks
webview.print();                        // the print dialog of the page
webview.clearSiteData();                // local storage, session storage and cookies of the page

Webview.builder().contextMenu(false);   // no right-click menu of the web view (the page's own
                                        // contextmenu listeners still work); or at runtime:
webview.setContextMenuEnabled(false);

Webview.builder().browserShortcuts(false); // no reload, find, print, zoom or inspector keys, no Ctrl+wheel
                                           // zoom (the page still hears the keys); or webview
                                           // .setBrowserShortcutsEnabled(false). WebView2's own
                                           // shortcuts and zoom control are switched off as well.
Webview.builder().applicationId("com.example.App"); // Linux: GLib program name, which the desktop
                                                    // matches with the .desktop file (set before the
                                                    // first window); ignored elsewhere

if (Webview.isWindowPlacementSupported()) {   // Windows and macOS; Wayland gives no positions
  WindowPosition p = webview.getPosition();
  webview.setPosition(100, 100);
  webview.center();
  webview.onMoved(pos -> save(pos));
}
webview.setAlwaysOnTop(true);
webview.setResizable(false);
```

### Permissions and Downloads

The web view decides on its own unless you give it a handler. Both handlers are called on the UI
thread, so answer quickly. If your handler throws, the web view decides.

```java
Webview.builder()
    .onPermission((origin, permission) -> permission == Permission.CAMERA
        ? PermissionDecision.ALLOW       // or DENY; DEFAULT leaves it to the web view
        : PermissionDecision.DEFAULT)
    .onDownload(request -> request.fileName().endsWith(".exe")
        ? DownloadDecision.cancel()
        : DownloadDecision.saveTo(Path.of(appHome, "downloads", request.fileName())))
    .build();
```

- `DownloadDecision.defaultBehavior()` on Windows shows the usual download UI. On Linux it saves into
  `~/Downloads` under the suggested name (a number is added if the name is taken).
- `ALLOW` and `DENY` are not remembered: the handler is asked again on every request. `DEFAULT`
  leaves it to the web view, which may remember what the user chose.
- Camera, microphone, location and clipboard exist only on a secure page (the app scheme or
  `https://`). On a page set with `setHTML`/`html(...)` the browser API is missing and the handler is
  never asked. Without a camera the request fails with `NotFoundError` before anyone is asked.
- `Webview.isPermissionAndDownloadControlSupported()` is `true` on Windows and Linux. On macOS the web
  view decides and the handlers are not called.

## Browser Data and Developer Tools

By default every jauri app shares one browser profile (`%APPDATA%\avaje-webview` on Windows,
WebKit's default session on Linux). Give each app its own with `dataDirectory`:

```java
Webview webview = Webview.builder()
    .dataDirectory(Path.of(appHome, ".cache"))  // local storage, cookies; caches in "cache"
    .enableDeveloperTools(true)
    .build();

webview.openDevTools(); // opens the Web Inspector in its own window
```

- `dataDirectory` applies to Windows and Linux; macOS keeps the data in the app's WebKit container.
- `openDevTools()` needs `enableDeveloperTools(true)`. On macOS it uses WebKit's private inspector
  API and does nothing where that isn't available.

## Multiple Windows

Multiple windows are supported on all platforms. Additional windows can be created from any
thread once the first window's event loop is running.

```java
try (var w1 = Webview.create(false)) {
    w1.bind("openSecond", _ -> {
        Thread.ofPlatform().start(() -> {
            try (var w2 = Webview.create(false)) {
                w2.setHTML("<h1>Window 2</h1>");
                w2.run();
            }
        });
        return "null";
    });
    w1.setHTML("<button onclick='openSecond()'>Open second window</button>");
    w1.run();
}
```

**macOS constraint:** the first `Webview` must be created on the OS main thread
(`-XstartOnFirstThread`). Additional windows may be created from background threads.

**Linux constraint:** the first `Webview` must be created on the thread that will call `run()`.
All subsequent windows dispatch their init to that thread automatically.

## Console output

```java
Webview webview = Webview.builder()
    .redirectConsole(true) // Defaults to false
    .build();
```

With `redirectConsole(true)`, `console.log`, `console.warn`, `console.error`, etc. are forwarded
to `java.lang.System.Logger` under the name `io.avaje.webview`. Configure your logging
framework to see webview JS console output.

## What is different from avaje-webview

Jauri Webview started from avaje-webview 0.29, follows its `main` branch (merged up to 0.31, window events, navigation hooks,
`evalResult`, user agent, content protection) and is developed for the [NEX App](https://github.com/nerotvlive/nex-app).
This is what we changed or added; the commit history of this repository has the details.

| Area | avaje-webview | Jauri Webview |
|------|---------------|---------------|
| **Coordinates** | `io.avaje:avaje-webview` | `com.zyneonstudios.apex:jauri-webview`, our own [Maven repository](https://maven.zyneonstudios.com) (package and module name stay `io.avaje.webview`) |
| **Calls into Java** | `bind` runs on the UI thread, a slow callback freezes the window | `bindAsync` returns a `CompletionStage`, the Promise settles whenever the work is done. `WebviewBindingException` rejects it with your own JSON |
| **Serving the frontend** | needs a local HTTP server (or `data:` / `setHTML`) | **App scheme**: `Builder.assets(...)` serves files from Java on all three platforms, like `tauri://`. No server, no open port |
| **Browser data** | one shared profile for all apps (`%APPDATA%\avaje-webview` on Windows) | `Builder.dataDirectory(...)` gives every app its own local storage and cookies |
| **Developer tools** | right click > Inspect only | `openDevTools()` opens the inspector from code, e.g. on F12 |
| **System backdrop** | | `Builder.backdrop(...)` and `setBackdrop(...)`: Mica, Mica Alt and Acrylic on Windows 11, vibrancy materials on macOS, wish lists per platform, `Webview.platform()` and the `data-backdrop` attribute for the page |
| **Window state** | maximize, unmaximize, fullscreen | additionally `isHidden` and `unminimizeWindow` (alias of `restoreWindow`), and the minimize/show/hide handling of upstream |
| **Windows** | | fixed borderless window sizing and resource cleanup (window classes, COM objects, event handlers) |
| **Linux** | | GTK window handling fixes (minimize, visibility), asset scheme on WebKitGTK |
| **Bridge hardening** | | brackets inside argument strings no longer cut the parameters, unknown bindings reject instead of hanging, exceptions in native callbacks can no longer terminate the JVM, control characters are escaped, CR/LF in asset headers is rejected |
| **Documentation** | | JavaDoc for the whole code base, exported to [`docs/`](docs) on every build |

Everything else, including the builder, the window API, multi window support, console redirection and GraalVM native
image support, comes from avaje-webview and works as before.

## Notable changes from webview_java

- Use **FFM** instead of JNA, no embedded native libraries
- Full **JPMS** support
- Pure **Java 25** implementation
- Support for **GraalVM native image**
- Builder pattern replaces constructors
- **Multi-window** support on macOS and Linux
- Extended window API: `setIcon`, `maximizeWindow`, `fullscreen`, `setDarkAppearance`, `setFixedSize`, `setMinSize`, `setMaxSize`
- Automatic **console redirection** (JS console -> Java logger)
- Remove dependency on `co.casterlabs.commons:platform`
- Remove dependency on `co.casterlabs.commons:io`
- Remove Lombok and Jetbrains annotations; replaced with JSpecify (`@NonNull`, `@Nullable`)

## Building

```sh
mvn clean package      # compiles, tests and builds the JavaDoc into docs/
mvn clean deploy       # the same, then uploads to the Zyneon Maven repository
```

The JavaDoc is exported to `docs/` in the repository root as part of the `package` phase, so it is up to date with every
build. Enable GitHub Pages for the `docs/` folder of the `main` branch to publish it.

## License

Jauri Webview is released under the [MIT License](LICENSE). It contains code of
[avaje-webview](https://github.com/avaje/avaje-webview) and [webview_java](https://github.com/webview/webview_java).
