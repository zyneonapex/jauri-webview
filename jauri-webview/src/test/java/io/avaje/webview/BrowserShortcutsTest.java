package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The keys and the wheel zoom of a browser can be switched off, the page still hears them. */
@Timeout(30)
class BrowserShortcutsTest {

  private static final String SCRIPT =
      """
      var heard = 0;
      window.addEventListener('keydown', function() { heard++; });
      function key(init) {
        var e = new KeyboardEvent('keydown', Object.assign({ bubbles: true, cancelable: true }, init));
        document.body.dispatchEvent(e);
        return e.defaultPrevented ? 'P' : '-';
      }
      function wheel(init) {
        var e = new WheelEvent('wheel', Object.assign({ bubbles: true, cancelable: true }, init));
        document.body.dispatchEvent(e);
        return e.defaultPrevented ? 'P' : '-';
      }
      var r = key({ key: 'F5' }) + key({ key: 'r', ctrlKey: true }) + key({ key: '+', ctrlKey: true })
        + key({ key: 'F12' }) + key({ key: 'a' }) + key({ key: 'c', ctrlKey: true })
        + wheel({ ctrlKey: true }) + wheel({}) + heard;
      window.done(r);
      """;

  private static String run(Webview.Builder builder) {
    final var result = new AtomicReference<String>("never called");
    try (var w = builder.html("<body>x</body>").build()) {
      w.bind(
          "done",
          req -> {
            result.set(req.replaceAll("[\\[\\]\"]", ""));
            w.close();
            return "null";
          });
      w.onPageLoaded(_ -> w.eval(SCRIPT));
      w.run();
    }
    return result.get();
  }

  @Test
  void browserKeysAndWheelZoomAreStoppedOnRequestButTheOthersAreNot() {
    // F5, Ctrl+R, Ctrl++, F12 and Ctrl+wheel are stopped; plain keys, Ctrl+C and the plain wheel not
    assertEquals("PPPP--P-" + "6", run(Webview.builder().browserShortcuts(false)));
  }

  @Test
  void theyWorkAsInABrowserByDefault() {
    assertEquals("-------" + "-6", run(Webview.builder()));
  }
}
