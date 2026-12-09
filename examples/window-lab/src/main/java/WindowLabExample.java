import io.avaje.webview.Backdrop;
import io.avaje.webview.CornerStyle;
import io.avaje.webview.FileFilter;
import io.avaje.webview.TitleBar;
import io.avaje.webview.Webview;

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
      <h2>Custom title bar</h2>
      <p>A borderless window with an area marked data-webview-drag, buttons that use window.jauri.window and a
         double click that maximizes. Same markers as Electron (-webkit-app-region) and Tauri
         (data-tauri-drag-region).</p>
      <div class="row">
        <button id="openBorderless">Borderless, own buttons</button>
        <button id="openOverlay">Borderless, buttons of the system</button>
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

    async function readState() {
      const state = await window.stateInfo();
      $('stateText').textContent = state.text;
    }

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

static String json(List<Path> paths) {
  return paths.stream()
      .map(p -> "\"" + p.toString().replace("\\", "\\\\").replace("\"", "\\\"") + "\"")
      .collect(Collectors.joining(",", "[", "]"));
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
          .html(HTML)
          .build();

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

  // needs JVM argument -XstartOnFirstThread on macOS
  webview.run();
}
