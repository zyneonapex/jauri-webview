package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@link Webview#reload()} loads the page again, and the bridge is there for the second load. */
@Timeout(30)
class ReloadTest {

  @Test
  void reloadLoadsThePageAgain() {
    final var loads = new AtomicInteger();
    final var page = "<html><body><script>window.loaded();</script></body></html>";
    try (var w = Webview.builder().html(page).build()) {
      w.bind(
          "loaded",
          _ -> {
            if (loads.incrementAndGet() == 1) {
              w.reload();
            } else {
              w.close();
            }
            return "null";
          });
      w.run();
    }
    assertEquals(2, loads.get());
  }

  @Test
  void reloadLoadsAPageThatWasNavigatedToAgain() throws Exception {
    // not a @TempDir: on Windows the web view can still hold the file when JUnit deletes it
    final var file = Files.createTempFile("jauri-reload", ".html");
    file.toFile().deleteOnExit();
    Files.writeString(file, "<html><body><script>window.loaded();</script></body></html>");
    final var loads = new AtomicInteger();
    try (var w = Webview.builder().html("<body>start</body>").build()) {
      w.bind(
          "loaded",
          _ -> {
            if (loads.incrementAndGet() == 1) {
              w.reload();
            } else {
              w.close();
            }
            return "null";
          });
      w.navigate(file.toUri().toString());
      w.run();
    }
    assertEquals(2, loads.get());
  }
}
