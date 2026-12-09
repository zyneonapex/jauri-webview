package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Which elements of a drag region start a window drag, in each {@link DragRegionMode}. The page
 * replaces the native drag with a counter and presses the mouse on four elements of a bar: the
 * bar itself, a text inside it, a button with {@code data-webview-no-drag}, and a plain button.
 */
@Timeout(30)
class DragRegionTest {

  private static final String PAGE =
      """
      <html><body>
        <header id="bar" data-jauri-drag-region>
          <span id="text">title</span>
          <button id="a" data-webview-no-drag>A</button>
          <button id="b">B</button>
        </header>
        <script>
          var n = 0;
          window.__avaje_wv_drag__ = function() { n++; };
          function press(id) {
            n = 0;
            document.getElementById(id).dispatchEvent(
                new MouseEvent('mousedown', { bubbles: true, button: 0, detail: 1 }));
            return n;
          }
          window.done(['bar', 'text', 'a', 'b'].map(press).join(','));
        </script>
      </body></html>
      """;

  private static String drags(Webview.Builder builder) {
    final var result = new AtomicReference<String>("never called");
    try (var w = builder.borderless(true).html(PAGE).build()) {
      w.bind(
          "done",
          req -> {
            result.set(req.replaceAll("[\\[\\]\"\\s]", ""));
            w.close();
            return "null";
          });
      w.run();
    }
    return result.get();
  }

  @Test
  void strictDragsOnlyTheMarkedElement() {
    assertEquals("1,0,0,0", drags(Webview.builder().dragRegionMode(DragRegionMode.STRICT)));
  }

  @Test
  void inheritDragsEverythingExceptNoDrag() {
    assertEquals("1,1,0,1", drags(Webview.builder().dragRegionMode(DragRegionMode.INHERIT)));
  }

  @Test
  void inheritExceptControlsIsTheDefaultAndSparesTheButtons() {
    assertEquals("1,1,0,0", drags(Webview.builder()));
    assertEquals(
        "1,1,0,0",
        drags(Webview.builder().dragRegionMode(DragRegionMode.INHERIT_EXCEPT_CONTROLS)));
  }
}
