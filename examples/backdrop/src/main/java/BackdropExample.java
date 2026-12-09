import io.avaje.webview.Backdrop;
import io.avaje.webview.Webview;

import java.util.stream.Collectors;
import java.util.stream.Stream;

// Backdrop Lab: shows every system material and which of them this system draws.
//
//   - Windows 11 shows Mica, Mica Alt and Acrylic, macOS shows its vibrancy materials, other
//     systems fall back to a plain window.
//   - .backdrop(AUTO) picks the best material of the platform. Name a list to choose yourself:
//     .backdrop(Backdrop.MICA_ALT, Backdrop.MICA, Backdrop.WINDOW_BACKGROUND)
//   - The page makes html and body transparent only while a material is shown, using the
//     data-backdrop attribute the library puts on <html>, so one page serves every system.
//
// Run: java --enable-native-access=ALL-UNNAMED -cp <jauri-webview classes or jar> BackdropExample.java
// (macOS also needs -XstartOnFirstThread)

String HTML =
"""
<!DOCTYPE html>
<html>
<head>
  <meta charset="UTF-8">
  <title>Backdrop Lab</title>
  <style>
    * { margin: 0; padding: 0; box-sizing: border-box; }

    :root { color-scheme: light dark; }

    /* a material needs a see-through page; without one the page keeps a solid color */
    html[data-backdrop] body { background: transparent; }
    html:not([data-backdrop]) body { background: Canvas; }

    body {
      font-family: system-ui, "Segoe UI", sans-serif;
      color: CanvasText;
      min-height: 100vh;
      padding: 22px 26px;
      display: grid;
      grid-template-columns: 300px 1fr;
      gap: 22px;
      user-select: none;
    }

    h1 { font-size: 1.25rem; font-weight: 600; }
    h2 {
      font-size: 0.72rem; font-weight: 600; letter-spacing: 0.08em; text-transform: uppercase;
      opacity: 0.6; margin: 18px 0 8px;
    }
    .sub { opacity: 0.65; font-size: 0.85rem; margin-top: 4px; }

    .tint { background: color-mix(in srgb, Canvas 45%, transparent); }
    .line { border: 1px solid color-mix(in srgb, CanvasText 14%, transparent); }

    .choice {
      display: block; width: 100%; text-align: left; cursor: pointer;
      padding: 9px 12px; margin-bottom: 6px; border-radius: 8px; color: inherit;
      font: inherit; background: transparent;
      border: 1px solid color-mix(in srgb, CanvasText 12%, transparent);
    }
    .choice:hover:not(:disabled) { background: color-mix(in srgb, CanvasText 9%, transparent); }
    .choice.active {
      background: color-mix(in srgb, AccentColor 28%, transparent);
      border-color: color-mix(in srgb, AccentColor 70%, transparent);
    }
    .choice:disabled { opacity: 0.4; cursor: not-allowed; }
    .choice b { font-weight: 600; font-size: 0.9rem; }
    .choice small { display: block; opacity: 0.7; font-size: 0.75rem; margin-top: 2px; }

    main { padding: 22px 24px; border-radius: 12px; align-self: start; }
    .big { font-size: 1.9rem; font-weight: 600; margin: 4px 0 2px; }
    dl { display: grid; grid-template-columns: 150px 1fr; gap: 8px 12px; margin: 18px 0; font-size: 0.9rem; }
    dt { opacity: 0.6; }
    code, pre {
      font-family: ui-monospace, Consolas, monospace; font-size: 0.82rem;
      background: color-mix(in srgb, CanvasText 10%, transparent); border-radius: 6px;
    }
    code { padding: 1px 6px; }
    pre { padding: 12px 14px; margin-top: 6px; overflow-x: auto; user-select: text; }

    .row { display: flex; gap: 8px; margin-top: 14px; }
    .row .choice { width: auto; margin: 0; }
  </style>
</head>
<body>
  <aside>
    <h1>Backdrop Lab</h1>
    <p class="sub" id="platform">&nbsp;</p>
    <div id="groups"></div>
  </aside>

  <main class="tint line">
    <div class="sub">Material in use</div>
    <div class="big" id="current">none</div>
    <p class="sub" id="description"></p>

    <dl>
      <dt>data-backdrop</dt><dd><code id="attribute">(not set)</code></dd>
      <dt>Page background</dt><dd id="pageBackground">solid</dd>
    </dl>

    <div class="sub">In your code</div>
    <pre id="code"></pre>

    <div class="row">
      <button class="choice" id="light">Light</button>
      <button class="choice" id="dark">Dark</button>
    </div>
  </main>

  <script>
    const root = document.documentElement;
    const groups = [
      ['Everywhere', ['NONE', 'AUTO']],
      ['Windows 11', ['MICA', 'MICA_ALT', 'ACRYLIC']],
      ['macOS', ['SIDEBAR', 'WINDOW_BACKGROUND', 'UNDER_WINDOW', 'HUD', 'POPOVER']],
    ];
    const text = {
      NONE: 'No material, a plain window.',
      AUTO: 'The best material of this platform, nothing where there is none.',
      MICA: 'Subtle wallpaper tint, for the main window.',
      MICA_ALT: 'Stronger tint, behind tabbed title bars.',
      ACRYLIC: 'Blurred and frosted, for flyouts and menus.',
      SIDEBAR: 'Source lists and sidebars, as in Finder.',
      WINDOW_BACKGROUND: 'Ordinary window background, the macOS Mica.',
      UNDER_WINDOW: 'A stronger blur of what is behind the window.',
      HUD: 'Dark, translucent heads-up displays.',
      POPOVER: 'The material of popovers.',
    };
    let supported = {};
    let chosen = 'AUTO';

    function render() {
      const box = document.getElementById('groups');
      box.innerHTML = '';
      for (const [title, names] of groups) {
        const h = document.createElement('h2');
        h.textContent = title;
        box.appendChild(h);
        for (const name of names) {
          const b = document.createElement('button');
          b.className = 'choice' + (name === chosen ? ' active' : '');
          b.disabled = !supported[name];
          b.innerHTML = '<b></b><small></small>';
          b.firstChild.textContent = name;
          b.lastChild.textContent = supported[name] ? text[name] : 'not available on this system';
          b.onclick = () => pick(name);
          box.appendChild(b);
        }
      }
      refresh();
    }

    async function pick(name) {
      chosen = name;
      await window.setBackdrop(name);
      render();
    }

    function refresh() {
      const value = root.getAttribute('data-backdrop');
      document.getElementById('current').textContent = value ? value : 'none';
      document.getElementById('description').textContent = text[chosen];
      document.getElementById('attribute').textContent = value ? 'data-backdrop="' + value + '"' : '(not set)';
      document.getElementById('pageBackground').textContent = value ? 'transparent, the material shows through' : 'solid, there is no material';
      document.getElementById('code').textContent = ['Webview.builder()', '    .backdrop(Backdrop.' + chosen + ')', '    .html(page)', '    .build();'].join(String.fromCharCode(10));
    }

    // the library sets and removes data-backdrop, so the page only has to watch it
    new MutationObserver(refresh).observe(root, { attributes: true, attributeFilter: ['data-backdrop'] });

    function theme(dark) {
      root.style.colorScheme = dark ? 'dark' : 'light';
      window.setDark(dark);
    }
    document.getElementById('light').onclick = () => theme(false);
    document.getElementById('dark').onclick = () => theme(true);

    refresh(); // shows data-backdrop at once, the list follows when Java has answered
    window.info().then(info => {
      supported = info.supported;
      document.getElementById('platform').textContent = info.platform + ', the window starts with AUTO';
      render();
    }).catch(e => {
      document.getElementById('platform').textContent = 'Could not ask Java: ' + e;
    });
  </script>
</body>
</html>
""";

void main() {
  Webview webview =
      Webview.builder()
          .title("Backdrop Lab")
          .width(980)
          .height(640)
          .backdrop(Backdrop.AUTO) // the best material of the platform, a plain window elsewhere
          .html(HTML)
          .build();

  // what this system can draw, for the buttons of the page
  webview.bind(
      "info",
      _ -> {
        var supported =
            Stream.of(Backdrop.values())
                .map(b -> "\"" + b + "\":" + Webview.isBackdropSupported(b))
                .collect(Collectors.joining(","));
        return "{\"platform\":\"" + Webview.platform() + "\",\"supported\":{" + supported + "}}";
      });

  webview.bind(
      "setBackdrop",
      req -> {
        // the argument arrives as JSON, for example ["MICA"]
        var name = req.replaceAll("[\\[\\]\"\\s]", "");
        webview.setBackdrop(Backdrop.valueOf(name));
        return "true";
      });

  webview.bind(
      "setDark",
      req -> {
        webview.setDarkAppearance(req.contains("true"));
        return "true";
      });

  // needs JVM argument -XstartOnFirstThread on macOS
  webview.run();
}
