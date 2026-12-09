import io.avaje.webview.Backdrop;
import io.avaje.webview.CornerStyle;
import io.avaje.webview.DownloadDecision;
import io.avaje.webview.DragRegionMode;
import io.avaje.webview.FileFilter;
import io.avaje.webview.PermissionDecision;
import io.avaje.webview.TitleBar;
import io.avaje.webview.Webview;
import io.avaje.webview.WebviewAsset;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletionStage;
import java.util.stream.Collectors;

// Window Lab: the window features of Jauri Webview in one place.
//
//   - System theme:    onThemeChanged and the data-system-theme attribute, followSystemTheme(true)
//   - Title bar:       TitleBar colors and CornerStyle (Windows 11, silently ignored elsewhere)
//   - Remember window: rememberWindow("window-lab") keeps size, maximized state and position
//   - File dialogs:    openFile, openFiles, saveFile, pickFolder
//   - Custom title bar: a second, borderless window with data-webview-drag and window.jauri.window
//
// Run: java --enable-native-access=ALL-UNNAMED -cp <jauri-webview classes or jar> WindowLabExample.java
// (macOS also needs -XstartOnFirstThread)

String HTML =
"""
<!DOCTYPE html>
<html>
<head>
  <meta charset="UTF-8">
  <title>Window Lab</title>
  <style>
    * { margin: 0; padding: 0; box-sizing: border-box; }
    :root { color-scheme: light dark; font-family: system-ui, "Segoe UI", sans-serif; }
    html[data-backdrop] body { background: transparent; }
    html:not([data-backdrop]) body { background: Canvas; }
    body { padding: 24px; color: CanvasText; }
    h1 { font-size: 24px; margin-bottom: 4px; }
    .lead { opacity: .65; margin-bottom: 20px; }
    .grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(380px, 1fr)); gap: 16px; }
    .card { border: 1px solid color-mix(in srgb, CanvasText 15%, transparent);
            background: color-mix(in srgb, Canvas 55%, transparent);
            border-radius: 12px; padding: 18px; }
    .card h2 { font-size: 15px; margin-bottom: 4px; }
    .card p { font-size: 13px; opacity: .65; margin-bottom: 12px; line-height: 1.45; }
    .row { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
    button { font: inherit; font-size: 13px; padding: 7px 14px; border-radius: 8px; cursor: pointer;
             border: 1px solid color-mix(in srgb, CanvasText 25%, transparent);
             background: color-mix(in srgb, Canvas 70%, transparent); color: CanvasText; }
    button:hover { background: color-mix(in srgb, CanvasText 10%, transparent); }
    button:disabled { opacity: .4; cursor: default; }
    dl { display: grid; grid-template-columns: auto 1fr; gap: 4px 14px; font-size: 13px; }
    dt { opacity: .6; }
    code, pre { font-family: ui-monospace, Consolas, monospace; font-size: 12px; }
    pre { background: color-mix(in srgb, CanvasText 8%, transparent); padding: 10px; border-radius: 8px;
          min-height: 40px; white-space: pre-wrap; word-break: break-all; }
  </style>
</head>
<body>
  <h1>Window Lab</h1>
  <p class="lead" id="platform">&nbsp;</p>

  <div class="grid">

    <section class="card">
      <h2>System theme</h2>
      <p>The app hears when the user switches between light and dark. The title bar follows, because the window
         is built with followSystemTheme(true). Change it in the settings of your system.</p>
      <dl>
        <dt>System theme</dt><dd id="theme">waiting for the page...</dd>
        <dt>data-system-theme</dt><dd><code id="attr">(not set)</code></dd>
        <dt>Heard by Java</dt><dd id="heard">0 times</dd>
      </dl>
    </section>

    <section class="card">
      <h2>Title bar colors</h2>
      <p id="barNote">Colors of the native title bar and the border, Windows 11 only.</p>
      <div class="row">
        <button class="bar" data-name="system">System</button>
        <button class="bar" data-name="midnight">Midnight</button>
        <button class="bar" data-name="rose">Rose</button>
        <button class="bar" data-name="forest">Forest</button>
      </div>
      <pre>webview.setTitleBar(TitleBar.of(0x1E1E2E, 0xCDD6F4).withBorder(0x313244));</pre>
    </section>

    <section class="card">
      <h2>Corners</h2>
      <p id="cornerNote">How the corners of the window are drawn, Windows 11 only.</p>
      <div class="row">
        <button class="corner" data-name="DEFAULT">Default</button>
        <button class="corner" data-name="SQUARE">Square</button>
        <button class="corner" data-name="ROUND">Round</button>
        <button class="corner" data-name="ROUND_SMALL">Small</button>
      </div>
      <pre>webview.setCornerStyle(CornerStyle.ROUND);</pre>
    </section>

    <section class="card">
      <h2>Remember the window</h2>
      <p>Resize, move or maximize this window, close it and start it again: it comes back the way you left it.
         The state is written when the window closes.</p>
      <dl>
        <dt>Saved in</dt><dd><code id="stateFile">-</code></dd>
        <dt>Content</dt><dd><pre id="stateText">nothing saved yet</pre></dd>
      </dl>
      <div class="row">
        <button id="refreshState">Read the file</button>
        <button id="forget">Forget it</button>
      </div>
    </section>

    <section class="card">
      <h2>File dialogs</h2>
      <p>The dialogs of the system. Cancel gives an empty result. Saving only asks for a path, nothing is written.</p>
      <div class="row">
        <button class="dialog" data-kind="openFile">Open file</button>
        <button class="dialog" data-kind="openFiles">Open files</button>
        <button class="dialog" data-kind="saveFile">Save as</button>
        <button class="dialog" data-kind="pickFolder">Pick folder</button>
      </div>
      <pre id="dialogResult">no dialog yet</pre>
    </section>

    <section class="card">
      <h2>Background color</h2>
      <p>backgroundColor(0x070707) is the color behind the page. It shows where the page paints nothing. The first
         window has a transparent page and shows it. The second page paints its own white and covers it. The third
         window is transparent, which leaves the color alone.</p>
      <div class="row">
        <button class="color" data-kind="shows">Page without background</button>
        <button class="color" data-kind="covered">Page with white background</button>
        <button class="color" data-kind="transparent">Transparent window</button>
        <button class="color" data-kind="borderless">Borderless, like the NEX App</button>
        <button class="color" data-kind="nexlike">With data directory, min size, dev tools</button>
        <button class="color" data-kind="assets">With the app scheme (assets)</button>
      </div>
    </section>

    <section class="card">
      <h2>Events</h2>
      <p>Maximize, restore, minimize or full-screen this window, drop files on it (they are only reported, never
         opened), or load a page that does not exist. Everything the library reports shows up here.</p>
      <div class="row">
        <button class="win" data-action="maximize">Maximize</button>
        <button class="win" data-action="restore">Restore</button>
        <button class="win" data-action="minimize">Minimize (comes back after 2 s)</button>
        <button class="win" data-action="fullscreen">Full screen</button>
        <button class="win" data-action="exitFullscreen">Leave full screen</button>
        <button id="failLoad">Load a missing page</button>
      </div>
      <div id="dropZone" style="margin: 10px 0; padding: 18px; border: 2px dashed #888; border-radius: 8px; text-align: center">
        Drop files here (they are only reported, never opened)
      </div>
      <pre id="events" style="max-height: 180px; overflow: auto; font-size: 12px"></pre>
    </section>

    <section class="card">
      <h2>Page tools, position, downloads</h2>
      <p>Each button calls one library method. Nothing happens unless you press it. The log of the Events card
         shows the answers.</p>
      <div class="row">
        <button class="tool" data-action="reload">reload()</button>
        <button class="tool" data-action="zoomIn">Zoom +</button>
        <button class="tool" data-action="zoomOut">Zoom -</button>
        <button class="tool" data-action="zoomReset">Zoom 100 %</button>
        <button class="tool" data-action="find">Find "Lab"</button>
        <button class="tool" data-action="clearFind">clearFind()</button>
        <button class="tool" data-action="print">print()</button>
        <button class="tool" data-action="menuOff">Context menu off</button>
        <button class="tool" data-action="menuOn">Context menu on</button>
        <button class="tool" data-action="position">getPosition()</button>
        <button class="tool" data-action="move">setPosition(100, 100)</button>
        <button class="tool" data-action="center">center()</button>
        <button class="tool" data-action="top">Always on top</button>
        <button class="tool" data-action="notTop">Not on top</button>
        <button class="tool" data-action="noResize">Not resizable</button>
        <button class="tool" data-action="resize">Resizable</button>
        <button class="tool" data-action="clearData">clearSiteData()</button>
      </div>
      <div class="row">
        <a id="dl" download="lab-test.txt" href="data:text/plain;base64,SGVsbG8gZnJvbSB0aGUgTGFiIQ==">Download a file (the Lab saves it to ~/Downloads/jauri-lab)</a>
        <label>onPermission answers
          <select id="permDecision">
            <option>DEFAULT</option>
            <option>ALLOW</option>
            <option selected>DENY</option>
          </select>
        </label>
        <button id="openPerm">Open permission test</button>
      </div>
    </section>

    <section class="card">
      <h2>Custom title bar</h2>
      <p>A borderless window with an area marked data-webview-drag, buttons that use window.jauri.window and a
         double click that maximizes. Same markers as Electron (-webkit-app-region) and Tauri
         (data-tauri-drag-region).</p>
      <div class="row">
        <button id="openBorderless">Borderless, own buttons</button>
        <button id="openOverlay">Borderless, buttons of the system</button>
        <button class="drag" data-mode="STRICT">Drag test: STRICT</button>
        <button class="drag" data-mode="INHERIT">Drag test: INHERIT</button>
        <button class="drag" data-mode="INHERIT_EXCEPT_CONTROLS">Drag test: INHERIT_EXCEPT_CONTROLS</button>
      </div>
      <p>The second one shows the real minimize, maximize and close buttons over the title bar, like Electron's
         titleBarOverlay (Windows). Hover the maximize button for the snap layouts of Windows 11.</p>
    </section>

  </div>

  <script>
    const $ = id => document.getElementById(id);

    function showTheme(dark, heard) {
      $('theme').textContent = dark ? 'dark' : 'light';
      $('attr').textContent = 'data-system-theme="' + document.documentElement.getAttribute('data-system-theme') + '"';
      $('heard').textContent = heard + (heard === 1 ? ' time' : ' times');
    }
    window.showTheme = showTheme;

    window.logEvent = text => {
      const log = $('events');
      log.textContent += new Date().toLocaleTimeString() + '  ' + text + '\\n';
      log.scrollTop = log.scrollHeight;
    };
    $('failLoad').onclick = () => window.failLoad();
    for (const b of document.querySelectorAll('.tool')) b.onclick = () => window.toolAction(b.dataset.action);
    $('permDecision').onchange = () => window.setPermissionDecision($('permDecision').value);
    $('openPerm').onclick = () => window.openPermissionTest();
    for (const b of document.querySelectorAll('.win')) b.onclick = () => window.windowAction(b.dataset.action);
    // the page's own drop handling keeps working next to onFileDrop
    $('dropZone').addEventListener('dragover', e => e.preventDefault());
    $('dropZone').addEventListener('drop', e => {
      e.preventDefault();
      logEvent('page saw drop of ' + e.dataTransfer.files.length + ' file(s): '
          + Array.from(e.dataTransfer.files).map(f => f.name).join(', '));
    });
    logEvent('listening for window state, drops, load failures and crashes');

    async function readState() {
      const state = await window.stateInfo();
      $('stateText').textContent = state.text;
    }

    for (const b of document.querySelectorAll('.color')) b.onclick = () => window.openColor(b.dataset.kind);
    for (const b of document.querySelectorAll('.bar')) b.onclick = () => window.titleBar(b.dataset.name);
    for (const b of document.querySelectorAll('.corner')) b.onclick = () => window.corners(b.dataset.name);
    for (const b of document.querySelectorAll('.dialog')) {
      b.onclick = async () => {
        $('dialogResult').textContent = 'waiting for you...';
        const result = await window[b.dataset.kind]();
        $('dialogResult').textContent = result.length ? result.join('\\n') : '(cancelled)';
      };
    }
    $('refreshState').onclick = readState;
    $('forget').onclick = async () => { await window.forgetState(); readState(); };
    $('openBorderless').onclick = () => window.openBorderless(false);
    $('openOverlay').onclick = () => window.openBorderless(true);
    for (const b of document.querySelectorAll('.drag')) b.onclick = () => window.openDragTest(b.dataset.mode);

    window.info().then(info => {
      $('platform').textContent = info.platform + ', title bar styling ' + (info.titleBarStyle ? 'supported' : 'not supported here');
      $('stateFile').textContent = info.stateFile;
      for (const b of document.querySelectorAll('.bar, .corner')) b.disabled = !info.titleBarStyle;
      if (!info.titleBarStyle) {
        $('barNote').textContent = 'Needs Windows 11, this system keeps its title bar.';
        $('cornerNote').textContent = 'Needs Windows 11, this system keeps its corners.';
      }
      readState();
    });
  </script>
</body>
</html>
""";

String OVERLAY =
"""
<!DOCTYPE html>
<html>
<head>
  <meta charset="UTF-8">
  <style>
    * { margin: 0; padding: 0; box-sizing: border-box; }
    :root { color-scheme: light dark; font-family: system-ui, "Segoe UI", sans-serif; }
    html[data-backdrop] body { background: transparent; }
    html:not([data-backdrop]) body { background: Canvas; }
    body { display: flex; flex-direction: column; height: 100vh; color: CanvasText; }
    /* the system draws its buttons in the corner and tells how much room they need */
    header { display: flex; align-items: center; height: 38px; padding: 0 var(--webview-controls-width, 0px) 0 14px;
             font-size: 13px; user-select: none; }
    main { padding: 24px; line-height: 1.5; }
    code { font-family: ui-monospace, Consolas, monospace; font-size: 12px; }
  </style>
</head>
<body>
  <header data-webview-drag>Borderless window, buttons of the system</header>
  <main>
    <p>The buttons in the corner are the real ones. The page keeps that corner free with
       <code>padding-right: var(--webview-controls-width)</code>.</p>
    <p>Drag the bar, double click it, hover the maximize button.</p>
  </main>
</body>
</html>
""";

String BORDERLESS =
"""
<!DOCTYPE html>
<html>
<head>
  <meta charset="UTF-8">
  <style>
    * { margin: 0; padding: 0; box-sizing: border-box; }
    :root { color-scheme: light dark; font-family: system-ui, "Segoe UI", sans-serif; }
    body { display: flex; flex-direction: column; height: 100vh; background: Canvas; color: CanvasText; }
    header { display: flex; align-items: center; height: 38px; padding-left: 14px; font-size: 13px;
             background: color-mix(in srgb, CanvasText 8%, Canvas); user-select: none; }
    header span { flex: 1; }
    header button { width: 46px; height: 38px; border: 0; background: transparent; color: inherit; font-size: 14px; }
    header button:hover { background: color-mix(in srgb, CanvasText 15%, transparent); }
    header button.close:hover { background: #c42b1c; color: white; }
    main { padding: 24px; line-height: 1.5; }
    code { font-family: ui-monospace, Consolas, monospace; font-size: 12px; }
  </style>
</head>
<body>
  <header data-webview-drag>
    <span>Borderless window</span>
    <button data-webview-no-drag onclick="jauri.window.minimize()">&#8211;</button>
    <button data-webview-no-drag onclick="jauri.window.toggleMaximize()">&#9633;</button>
    <button data-webview-no-drag class="close" onclick="jauri.window.close()">&#10005;</button>
  </header>
  <main>
    <p>Drag the bar to move the window, double click it to maximize.</p>
    <p><code>&lt;header data-webview-drag&gt;</code> marks the bar,
       <code>data-webview-no-drag</code> cuts the buttons out.</p>
  </main>
</body>
</html>
""";

static final String DRAG_TEST = """
<!doctype html>
<html>
<head>
  <meta charset="utf-8">
  <style>
    body { margin: 0; font-family: system-ui, sans-serif; background: #1b1b1b; color: #ddd; }
    header { display: flex; align-items: center; gap: 10px; height: 56px; padding: 0 14px;
             background: #2b2b2b; user-select: none; }
    header span { flex: 1; font-size: 13px; }
    button { padding: 8px 12px; border: 1px solid #555; background: #3a3a3a; color: inherit; }
    main { padding: 20px; line-height: 1.6; }
    #log { font-family: ui-monospace, Consolas, monospace; font-size: 12px; }
  </style>
</head>
<body>
  <header data-jauri-drag-region>
    <span>Text in a span of the bar</span>
    <button data-webview-no-drag onclick="hit('A: with no-drag')">A: with no-drag</button>
    <button onclick="hit('B: without')">B: without</button>
  </header>
  <main>
    <p>The bar is marked with data-jauri-drag-region. Try to drag it by the empty bar, by the text and by each
       button, and click each button. The counters show which clicks arrived.</p>
    <ul>
      <li>STRICT: only the empty bar drags; text and both buttons do not, both click.</li>
      <li>INHERIT: everything in the bar drags; only A (no-drag) clicks.</li>
      <li>INHERIT_EXCEPT_CONTROLS: the bar and the text drag; both buttons click and never drag.</li>
    </ul>
    <p id="log">A: 0 clicks, B: 0 clicks</p>
  </main>
  <script>
    var counts = { A: 0, B: 0 };
    function hit(name) {
      counts[name.charAt(0)]++;
      document.getElementById('log').textContent =
        'A: ' + counts.A + ' clicks, B: ' + counts.B + ' clicks';
    }
  </script>
</body>
</html>
""";

static String json(List<Path> paths) {
  return paths.stream()
      .map(p -> "\"" + p.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
      .collect(Collectors.joining(",", "[", "]"));
}

static Webview lab;
static volatile PermissionDecision permissionDecision = PermissionDecision.DENY;

static PermissionDecision decidePermission(String origin, io.avaje.webview.Permission permission) {
  final var decision = permissionDecision;
  log("permission asked: " + permission + " by " + origin + " -> " + decision);
  return decision;
}

/**
 * Camera, microphone and the rest only exist on a secure page, so the test runs in its own window
 * served by the app scheme. A page set with html() is not secure and has no navigator.mediaDevices.
 */
static final String PERMISSION_PAGE =
    """
    <!doctype html>
    <html><head><meta charset="utf-8"><style>
      :root { color-scheme: light dark; font-family: system-ui, "Segoe UI", sans-serif; }
      button { margin: 4px; padding: 6px 10px; }
      pre { font-size: 12px; }
    </style></head><body>
      <h3>Permission test</h3>
      <p id="secure"></p>
      <button data-k="camera">Camera</button>
      <button data-k="microphone">Microphone</button>
      <button data-k="location">Location</button>
      <button data-k="notifications">Notifications</button>
      <button data-k="clipboard">Clipboard read</button>
      <pre id="out"></pre>
      <script>
        const out = t => {
          document.getElementById('out').textContent += t + '\\n';
          if (window.report) window.report(t);
        };
        document.getElementById('secure').textContent =
            'secure context: ' + window.isSecureContext + ', origin: ' + location.origin;
        const media = c => {
          if (!navigator.mediaDevices) return Promise.reject(new Error('no navigator.mediaDevices'));
          return navigator.mediaDevices.getUserMedia(c).then(s => { s.getTracks().forEach(t => t.stop()); });
        };
        const tests = {
          camera: () => media({ video: true }),
          microphone: () => media({ audio: true }),
          location: () => new Promise((ok, no) =>
              navigator.geolocation.getCurrentPosition(ok, e => no(new Error('geolocation ' + e.code + ' ' + e.message)), { timeout: 15000 })),
          notifications: () => Notification.requestPermission().then(r => { if (r !== 'granted') throw new Error(r); }),
          clipboard: () => navigator.clipboard.readText().then(() => {})
        };
        for (const b of document.querySelectorAll('button')) b.onclick = () => {
          const k = b.dataset.k;
          out(k + ': asking');
          try {
            tests[k]().then(() => out(k + ': allowed'), e => out(k + ': ' + (e.name || '') + ' ' + (e.message || e)));
          } catch (e) {
            out(k + ': ' + e);
          }
        };
      </script>
    </body></html>
    """;

static void log(String text) {
  if (lab != null) {
    lab.eval("logEvent(" + quote(text) + ")");
  }
}

static String quote(String text) {
  return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "") + "\"";
}

void main() {
  // the same place the library uses, so the page can show the file
  Path stateFile = Path.of(System.getProperty("user.home"), ".jauri-webview", "window-window-lab.properties");
  int[] heard = {0};

  Webview webview =
      Webview.builder()
          .title("Window Lab")
          .width(1000)
          .height(760)
          .backdrop(Backdrop.AUTO)      // so the title bar colors sit on a nice window
          .followSystemTheme(true)       // the title bar turns dark and light with the system
          .rememberWindow("window-lab")  // size, maximized state and position come back
          .onPermission((origin, permission) -> decidePermission(origin, permission))
          .onDownload(
              request -> {
                log("download: " + request);
                return DownloadDecision.saveTo(
                    Path.of(System.getProperty("user.home"), "Downloads", "jauri-lab", request.fileName()));
              })
          .html(HTML)
          .build();
  lab = webview;

  webview.onWindowState(state -> webview.eval("logEvent(" + quote("state: " + state) + ")"));
  webview.onMaximized(() -> webview.eval("logEvent('maximized')"));
  webview.onUnmaximized(() -> webview.eval("logEvent('unmaximized')"));
  webview.onLoadFailed(f -> webview.eval("logEvent(" + quote("load failed: " + f) + ")"));
  webview.onCrashed(reason -> webview.eval("logEvent(" + quote("crashed: " + reason) + ")"));
  webview.onFileDrop(
      drop -> webview.eval("logEvent(" + quote("dropped " + drop.paths() + " at " + drop.x() + "," + drop.y()) + ")"));
  webview.bind(
      "windowAction",
      req -> {
        switch (req.replaceAll("[\\[\\]\"\\s]", "")) {
          case "maximize" -> webview.maximizeWindow();
          case "restore" -> {
            webview.unmaximizeWindow();
            webview.exitFullscreen();
            webview.restoreWindow();
          }
          case "minimize" -> {
            webview.minimizeWindow();
            Thread.ofPlatform()
                .start(
                    () -> {
                      try {
                        Thread.sleep(2000);
                      } catch (final InterruptedException e) {
                        Thread.currentThread().interrupt();
                      }
                      webview.restoreWindow();
                    });
          }
          case "fullscreen" -> webview.fullscreen();
          case "exitFullscreen" -> webview.exitFullscreen();
          default -> {}
        }
        return "null";
      });

  webview.bind(
      "setPermissionDecision",
      req -> {
        permissionDecision = PermissionDecision.valueOf(req.replaceAll("[\\[\\]\"\\s]", ""));
        log("onPermission now answers " + permissionDecision);
        return "null";
      });

  webview.bind(
      "openPermissionTest",
      _ -> {
        Thread.ofPlatform()
            .start(
                () -> {
                  final var body = PERMISSION_PAGE.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                  // a fresh profile each time, so no answer of an earlier run is remembered
                  final Path profile;
                  try {
                    profile = Files.createTempDirectory("lab-permissions");
                  } catch (java.io.IOException e) {
                    throw new java.io.UncheckedIOException(e);
                  }
                  try (var second =
                      Webview.builder()
                          .title("Permission test")
                          .width(560)
                          .height(420)
                          .onPermission((origin, permission) -> decidePermission(origin, permission))
                          .dataDirectory(profile)
                          .assets("labperm", request -> WebviewAsset.ok("text/html", body))
                          .build()) {
                    second.bind(
                        "report",
                        req -> {
                          log("permission test: " + req.replaceAll("^\\[\"|\"\\]$", ""));
                          return "null";
                        });
                    second.navigate(Webview.assetOrigin("labperm") + "/index.html");
                    second.run();
                  }
                });
        return "null";
      });

  webview.bind(
      "toolAction",
      req -> {
        switch (req.replaceAll("[\\[\\]\"\\s]", "")) {
          case "reload" -> webview.reload();
          case "zoomIn" -> webview.setZoom(webview.getZoom() + 0.1);
          case "zoomOut" -> webview.setZoom(Math.max(0.2, webview.getZoom() - 0.1));
          case "zoomReset" -> webview.setZoom(1.0);
          case "find" -> webview.findInPage("Lab", false, false);
          case "clearFind" -> webview.clearFind();
          case "print" -> webview.print();
          case "menuOff" -> webview.setContextMenuEnabled(false);
          case "menuOn" -> webview.setContextMenuEnabled(true);
          case "position" ->
              log(
                  Webview.isWindowPlacementSupported()
                      ? "position: " + webview.getPosition()
                      : "position: not supported on this system");
          case "move" -> webview.setPosition(100, 100);
          case "center" -> webview.center();
          case "top" -> webview.setAlwaysOnTop(true);
          case "notTop" -> webview.setAlwaysOnTop(false);
          case "noResize" -> webview.setResizable(false);
          case "resize" -> webview.setResizable(true);
          case "clearData" -> webview.clearSiteData();
          default -> {}
        }
        if (req.contains("zoom")) {
          log("zoom: " + webview.getZoom());
        }
        return "null";
      });

  webview.bind(
      "failLoad",
      _ -> {
        // a second window, so the Lab keeps its page
        Thread.ofPlatform()
            .start(
                () -> {
                  try (var second =
                      Webview.builder().title("Missing page").width(420).height(220).html("<body>x</body>").build()) {
                    second.onLoadFailed(f -> webview.eval("logEvent(" + quote("load failed: " + f) + ")"));
                    var once = new java.util.concurrent.atomic.AtomicBoolean();
                    second.onPageLoaded(
                        _ -> {
                          if (once.compareAndSet(false, true)) {
                            second.navigate("file:///definitely/not/here.html");
                          }
                        });
                    second.run();
                  }
                });
        return "null";
      });

  webview.onThemeChanged(
      dark -> {
        heard[0]++;
        webview.eval("showTheme(" + dark + "," + heard[0] + ")");
      });

  webview.bind(
      "info",
      _ ->
          "{\"platform\":\"" + Webview.platform() + "\",\"titleBarStyle\":" + Webview.isTitleBarStyleSupported()
              + ",\"stateFile\":" + quote(stateFile.toString()) + "}");

  webview.bind(
      "stateInfo",
      _ -> {
        try {
          return "{\"text\":" + quote(Files.exists(stateFile)
              ? Files.readString(stateFile).lines().filter(l -> !l.startsWith("#")).collect(Collectors.joining("\n"))
              : "nothing saved yet, close the window once") + "}";
        } catch (Exception e) {
          return "{\"text\":" + quote(e.toString()) + "}";
        }
      });

  webview.bind(
      "forgetState",
      _ -> {
        try {
          Files.deleteIfExists(stateFile);
        } catch (Exception ignored) {
        }
        return "null";
      });

  webview.bind(
      "titleBar",
      req -> {
        String name = req.replaceAll("[\\[\\]\"\\s]", "");
        webview.setTitleBar(
            switch (name) {
              case "midnight" -> TitleBar.of(0x1E1E2E, 0xCDD6F4).withBorder(0x313244);
              case "rose" -> TitleBar.of(0xF5C2E7, 0x45283C).withBorder(0xF38BA8);
              case "forest" -> TitleBar.of(0x1F3D2B, 0xD9F0DF).withBorder(0x40916C);
              default -> TitleBar.SYSTEM;
            });
        return "null";
      });

  webview.bind(
      "corners",
      req -> {
        webview.setCornerStyle(CornerStyle.valueOf(req.replaceAll("[\\[\\]\"\\s]", "")));
        return "null";
      });

  FileFilter text = FileFilter.of("Text files", "txt", "md");
  FileFilter all = FileFilter.of("All files");
  webview.bindAsync("openFile", _ -> webview.openFile("Open a file", text, all).thenApply(o -> json(o.stream().toList())));
  webview.bindAsync("openFiles", _ -> webview.openFiles("Open files", text, all).thenApply(paths -> json(paths)));
  webview.bindAsync("saveFile", _ -> webview.saveFile("Save as", "notes.txt", text).thenApply(o -> json(o.stream().toList())));
  webview.bindAsync("pickFolder", _ -> webview.pickFolder("Pick a folder").thenApply(o -> json(o.stream().toList())));

  webview.bind(
      "openColor",
      req -> {
        String kind = req.replaceAll("[\\[\\]\"\\s]", "");
        Thread.ofPlatform()
            .start(
                () -> {
                  var builder = Webview.builder().title("Background " + kind).width(420).height(260).backgroundColor(0x070707);
                  String page = kind.equals("covered") ? "background:#fff;color:#000" : "background:transparent;color:#ddd";
                  if (kind.equals("transparent")) {
                    builder.transparent(true);
                  }
                  if (kind.equals("borderless")) {
                    builder.borderless(true, true);
                  }
                  if (kind.equals("nexlike")) {
                    try {
                      builder
                          .minSize(1024, 576)
                          .width(1100)
                          .height(640)
                          .enableDeveloperTools(true)
                          .borderless(true, true)
                          .dataDirectory(java.nio.file.Files.createTempDirectory("lab-color"));
                    } catch (java.io.IOException e) {
                      throw new java.io.UncheckedIOException(e);
                    }
                  }
                  if (kind.equals("assets")) {
                    final var body = ("<body style='background:transparent;color:#ddd;font-family:sans-serif'><h2>assets</h2></body>")
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                    builder.assets("labapp", request -> WebviewAsset.ok("text/html", body));
                  }
                  if (kind.equals("assets")) {
                    try (var second = builder.build()) {
                      second.navigate(Webview.assetOrigin("labapp") + "/index.html");
                      second.run();
                    }
                    return;
                  }
                  try (var second = builder.html("<body style='" + page + ";font-family:sans-serif'><h2>" + kind + "</h2></body>").build()) {
                    second.run();
                  }
                });
        return "null";
      });

  webview.bind(
      "openBorderless",
      req -> {
        boolean overlay = req.contains("true");
        Thread.ofPlatform()
            .start(
                () -> {
                  var builder = Webview.builder().title("Borderless").width(520).height(320).borderless(true, true);
                  if (overlay) {
                    builder.titleBarOverlay(true).backdrop(Backdrop.AUTO).followSystemTheme(true).html(OVERLAY);
                  } else {
                    builder.html(BORDERLESS);
                  }
                  try (var second = builder.build()) {
                    second.run();
                  }
                });
        return "null";
      });

  webview.bind(
      "openDragTest",
      req -> {
        var mode = DragRegionMode.valueOf(req.replaceAll("[\\[\\]\"\\s]", ""));
        Thread.ofPlatform()
            .start(
                () -> {
                  try (var second =
                      Webview.builder()
                          .title("Drag test " + mode)
                          .dragRegionMode(mode)
                          .width(640)
                          .height(280)
                          .borderless(true, true)
                          .html(DRAG_TEST)
                          .build()) {
                    second.run();
                  }
                });
        return "null";
      });

  // needs JVM argument -XstartOnFirstThread on macOS
  webview.run();
}
