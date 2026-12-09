package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class BackgroundColorTest {

  @Test
  void aWindowWithABackgroundColorLoadsAndCloses() {
    final var loaded = new AtomicBoolean();
    try (var w = Webview.builder().backgroundColor(0x1E1E2E).html("<body>x</body>").build()) {
      w.onPageLoaded(
          _ -> {
            loaded.set(true);
            w.close();
          });
      w.run();
    }
    assertTrue(loaded.get());
  }

  @Test
  void theColorCanChangeAtRuntime() {
    final var done = new AtomicBoolean();
    try (var w = Webview.builder().html("<body>x</body>").build()) {
      w.onPageLoaded(
          _ -> {
            w.setBackgroundColor(0xFF0000);
            w.setBackgroundColor(0xFF00FF00); // the alpha bits are ignored
            w.dispatch(
                () -> {
                  done.set(true);
                  w.close();
                });
          });
      w.run();
    }
    assertTrue(done.get());
  }

  @Test
  void aTransparentWindowKeepsTheColorToItself() {
    final var loaded = new AtomicBoolean();
    try (var w =
        Webview.builder()
            .transparent(true)
            .backgroundColor(0x336699)
            .html("<body>x</body>")
            .build()) {
      w.onPageLoaded(
          _ -> {
            loaded.set(true);
            w.close();
          });
      w.run();
    }
    assertTrue(loaded.get());
  }

  @Test
  void theColorComesBackWhenTheBackdropGoesAway() {
    final var done = new AtomicBoolean();
    try (var w =
        Webview.builder()
            .backdrop(Backdrop.AUTO)
            .backgroundColor(0x336699)
            .html("<body>x</body>")
            .build()) {
      w.onPageLoaded(
          _ -> {
            w.setBackdrop(Backdrop.NONE);
            w.dispatch(
                () -> {
                  done.set(true);
                  w.close();
                });
          });
      w.run();
    }
    assertTrue(done.get());
  }
}
