package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class SystemThemeTest {

  @Test
  void listenerHearsTheSystemThemeAndThePageSeesIt() {
    final var dark = new AtomicReference<Boolean>();
    final var attribute = new AtomicReference<String>();
    try (var w = Webview.builder().followSystemTheme(true).html("<body></body>").build()) {
      w.onThemeChanged(
          value -> {
            dark.set(value);
            w.evalResult("document.documentElement.getAttribute('data-system-theme')")
                .whenComplete(
                    (v, e) -> {
                      attribute.set(e != null ? e.toString() : v);
                      w.close();
                    });
          });
      w.run();
    }
    assertNotNull(dark.get());
    assertEquals(dark.get() ? "\"dark\"" : "\"light\"", attribute.get());
  }

  @Test
  void followingIsOffByDefaultAndTheListenerStillWorks() {
    final var heard = new AtomicReference<Boolean>();
    try (var w = Webview.builder().html("<body></body>").build()) {
      w.onThemeChanged(
          value -> {
            heard.set(value);
            w.close();
          });
      w.run();
    }
    assertTrue(heard.get() != null);
  }
}
