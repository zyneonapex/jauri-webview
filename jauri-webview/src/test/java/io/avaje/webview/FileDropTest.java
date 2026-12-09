package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Files dropped on the page are never loaded unless the app wants it. The page dispatches the
 * events of a drop of a file and of text, and reports whether somebody called {@code
 * preventDefault()}, which is what stops the web view from opening the file.
 */
@Timeout(30)
class FileDropTest {

  private static final String PAGE =
      """
      <html><body><div id="own">own</div><script>
        function drag(type, kind, target) {
          var dt = new DataTransfer();
          if (kind === 'file') { dt.items.add(new File(['x'], 'a.html', { type: 'text/html' })); }
          else { dt.setData('text/plain', 'hello'); }
          var e = new DragEvent(type, { bubbles: true, cancelable: true, dataTransfer: dt });
          (target || document.body).dispatchEvent(e);
          return e.defaultPrevented ? 'P' : '-';
        }
        document.getElementById('own').addEventListener('drop', function(e) { e.preventDefault(); });
        window.done([
          drag('dragover', 'file'), drag('drop', 'file'),   // nobody handles it
          drag('dragover', 'text'), drag('drop', 'text'),   // text is not ours to stop
          drag('drop', 'file', document.getElementById('own'))  // the page handles it
        ].join(''));
      </script></body></html>
      """;

  private static String run(Webview.Builder builder) {
    final var result = new AtomicReference<String>("never called");
    try (var w = builder.html(PAGE).build()) {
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
  void droppedFilesDoNotNavigateByDefault() {
    // file events are stopped, text is left alone, the page's own handler stopped its own drop
    assertEquals("PP--P", run(Webview.builder()));
  }

  @Test
  void aBrowserLikeWindowLeavesTheDropAlone() {
    assertEquals("----P", run(Webview.builder().fileNavigation(true)));
  }

  @Test
  void listeningForDropsTurnsTheFeatureOnForThePage() {
    final var result = new AtomicReference<String>("never called");
    try (var w = Webview.builder().html("<body>x</body>").build()) {
      w.onFileDrop(_ -> {});
      // a drop happens on a loaded page, so that is where the flag has to be
      w.onPageLoaded(_ -> w.eval("window.done(String(window.__jauri_file_drop__))"));
      w.bind(
          "done",
          req -> {
            result.set(req.replaceAll("[\\[\\]\"\\s]", ""));
            w.close();
            return "null";
          });
      w.run();
    }
    assertEquals("true", result.get());
  }

  @Test
  void aWindowWithoutAListenerDoesNotAcceptDrops() {
    final var page =
        """
        <html><body><script>window.done(String(window.__jauri_file_drop__));</script></body></html>
        """;
    final var result = new AtomicReference<String>("never called");
    try (var w = Webview.builder().html(page).build()) {
      w.bind(
          "done",
          req -> {
            result.set(req.replaceAll("[\\[\\]\"\\s]", ""));
            w.close();
            return "null";
          });
      w.run();
    }
    assertEquals("undefined", result.get());
  }
}
