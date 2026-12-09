package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** Zoom, the context menu, and searching the page. */
@Timeout(30)
class PageToolsTest {

  /** Loads {@code body}, runs {@code script} on the loaded page and returns what it reports. */
  private static String run(Webview.Builder builder, String body, String script) {
    final var result = new AtomicReference<String>("never called");
    try (var w = builder.html(body).build()) {
      w.bind(
          "done",
          req -> {
            result.set(req.replaceAll("[\\[\\]\"]", ""));
            w.close();
            return "null";
          });
      w.onPageLoaded(_ -> w.eval(script));
      w.run();
    }
    return result.get();
  }

  private static final String CONTEXT_MENU =
      """
      var own = 0;
      document.getElementById('own').addEventListener('contextmenu', function(e) { own++; });
      function press(target) {
        var e = new MouseEvent('contextmenu', { bubbles: true, cancelable: true });
        target.dispatchEvent(e);
        return e.defaultPrevented ? 'P' : '-';
      }
      var r = press(document.body) + press(document.getElementById('own')) + own;
      window.done(r);
      """;

  private static final String PAGE = "<body><div id=own>own</div></body>";

  @Test
  void theContextMenuOfTheWebViewIsStoppedOnRequestButNotForThePage() {
    // a menu nobody handled is stopped, the page's own listener still hears the click
    assertEquals("PP1", run(Webview.builder().contextMenu(false), PAGE, CONTEXT_MENU));
  }

  @Test
  void theContextMenuIsAllowedByDefault() {
    assertEquals("--1", run(Webview.builder(), PAGE, CONTEXT_MENU));
  }

  @Test
  void zoomIsRememberedAndMustBePositive() {
    try (var w = Webview.builder().html("<body>x</body>").build()) {
      assertEquals(1.0, w.getZoom());
      w.setZoom(1.5);
      assertEquals(1.5, w.getZoom());
      assertThrows(IllegalArgumentException.class, () -> w.setZoom(0));
      assertThrows(IllegalArgumentException.class, () -> w.setZoom(-1));
      w.onPageLoaded(_ -> w.close());
      w.run();
    }
  }

  @Test
  void findInPageSelectsTheMatch() {
    final var result = new AtomicReference<String>("never called");
    try (var w = Webview.builder().html("<body>hello world hello</body>").build()) {
      w.bind(
          "done",
          req -> {
            result.set(req.replaceAll("[\\[\\]\"]", ""));
            w.close();
            return "null";
          });
      w.onPageLoaded(
          _ -> {
            w.findInPage("WORLD", false, false);
            w.eval("window.done(window.getSelection().toString())");
          });
      w.run();
    }
    assertEquals("world", result.get());
  }
}
