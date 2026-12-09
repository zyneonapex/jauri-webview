package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * A page that calls a binding while it loads must find it, however the binding was registered:
 * right after {@code build()}, together with a backdrop, or with several bindings in a row. The
 * scripts that carry the bridge are replaced on every {@code bind}; a page that is created in the
 * middle of that must never miss them.
 */
@Timeout(30)
class BridgeOrderTest {

  private static final String PAGE =
      """
      <html><body><script>
        window.first().then(a => window.second(a)).then(r => window.done(r));
      </script></body></html>
      """;

  private static String run(Webview.Builder builder) {
    final var result = new AtomicReference<String>("never called");
    try (var w = builder.html(PAGE).build()) {
      w.bind("first", _ -> "\"A\"");
      w.bind("second", req -> "\"" + req.replaceAll("[\\[\\]\"]", "") + "B\"");
      w.bind(
          "done",
          req -> {
            result.set(req);
            w.close();
            return "null";
          });
      w.run();
    }
    return result.get();
  }

  @Test
  void bindingsAreThereWhenThePageLoads() {
    assertEquals("[\"AB\"]", run(Webview.builder()));
  }

  @Test
  void bindingsAreThereWithABackdrop() {
    assertEquals("[\"AB\"]", run(Webview.builder().backdrop(Backdrop.AUTO)));
  }

  @Test
  void bindingsAreThereForBorderlessWindows() {
    assertEquals("[\"AB\"]", run(Webview.builder().borderless(true).backdrop(Backdrop.AUTO)));
  }

  @Test
  void borderlessPagesGetTheWindowButtons() {
    final var result = new AtomicReference<String>("never called");
    final var page =
        """
        <html><body data-tauri-drag-region><script>
          window.jauri.window.isMaximized().then(v => window.done(typeof window.jauri.window.minimize + ':' + v));
        </script></body></html>
        """;
    try (var w = Webview.builder().borderless(true).html(page).build()) {
      w.bind(
          "done",
          req -> {
            result.set(req);
            w.close();
            return "null";
          });
      w.run();
    }
    assertEquals("[\"function:false\"]", result.get());
  }
}
