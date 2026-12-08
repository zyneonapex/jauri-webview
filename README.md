![Supported JVM Versions](https://img.shields.io/badge/JVM-25+-brightgreen.svg?&logo=openjdk)
[![License](https://img.shields.io/badge/License-MIT-blue)](https://github.com/zyneonapex/jauri-webview/blob/main/LICENSE)
[![Repository version](https://img.shields.io/badge/Nerofy_Snapshots-0.30-purple)](https://maven.zyneonstudios.com/#/snapshots/com/zyneonstudios/apex/jauri-webview/0.30)
[![Version](https://img.shields.io/badge/Version-0.30-pink)](https://github.com/zyneonapex/jauri-webview/releases)

## jauri-webview

Jauri Webview wraps native platform webview engines to provide a clean interface for building modern cross-platform GUIs.

Uses **Java 25 FFM** (Foreign Function & Memory) to call native libraries directly.

This is an extended fork of [avaje-webview](https://github.com/avaje/avaje-webview) which is an enhanced fork of [webview_java](https://github.com/webview/webview_java) with some [major differences](#notable-changes-from-upstream)

## Platform requirements

| Platform | Engine | Requirement |
|----------|--------|-------------|
| **Linux** | WebKitGTK 6.0 | `libgtk-4`, `libwebkitgtk-6.0`, `libjavascriptcoregtk-6.0` must be installed |
| **macOS** | WKWebView | Built into macOS |
| **Windows** | WebView2 (Edge) | Microsoft Edge must be installed (pre-installed on Windows 10+) |

Linux install example for Arch and Debian-based distros:
```sh
sudo pacman -S gtk4 webkit2gtk-4.1 webkitgtk-6.0 --needed
```

```sh
sudo apt-get install libgtk-4-1 libwebkitgtk-6.0-4 libjavascriptcoregtk-6.0-1
```

## How to use

#### Add dependency

```xml
<repository>
    <id>zyneonapex-snapshots</id>
    <name>Zyneon Apex Maven repository</name>
    <url>https://maven.zyneonstudios.com/snapshots</url>
</repository>

<dependency>
    <groupId>com.zyneonstudios.apex</groupId>
    <artifactId>jauri-webview</artifactId>
    <version>0.37</version>
</dependency>
```
#### JVM flags

On **macOS**, the first webview must be created on the OS main thread. Pass `-XstartOnFirstThread` to the JVM:

```sh
java -XstartOnFirstThread --enable-native-access=ALL-UNNAMED -jar myapp.jar
```

#### Build a Webview

```java
Webview webview = Webview.builder()
    .enableDeveloperTools(true)
    .title("My App")
    .html("<h1>Hello World</h1>")
    .build();

webview.run();
```

Or navigate to a URL:

```java
Webview webview = Webview.builder()
    .title("My App")
    .navigate("https://avaje.io")
    .build();

webview.run();
```

## Options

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

## Notable changes in avaje-webview from webview_java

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
