package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class TitleBarTest {

  @Test
  void colorsAreMaskedAndKeepTheRest() {
    final var bar = TitleBar.of(0x11FF2233, 0x445566).withBorder(0xFF778899);
    assertEquals(0x2233, bar.caption() & 0xFFFF);
    assertEquals(0x00FF2233 & 0xFFFFFF, bar.caption());
    assertEquals(0x445566, bar.text());
    assertEquals(0x778899, bar.border());
    assertNull(TitleBar.SYSTEM.caption());
  }

  @Test
  void onlyWindows11CanStyleTheTitleBar() {
    if (Webview.platform() != Platform.WINDOWS) {
      assertFalse(Webview.isTitleBarStyleSupported());
    }
  }

  @Test
  void nullsAreRejected() {
    assertThrows(NullPointerException.class, () -> Webview.builder().titleBar(null));
    assertThrows(NullPointerException.class, () -> Webview.builder().cornerStyle(null));
  }

  @Test
  void windowsBuildAndRunWithStyleWhatEverTheSystem() {
    final var loaded = new AtomicBoolean();
    try (var w =
        Webview.builder()
            .titleBar(TitleBar.of(0x202020, 0xFFFFFF).withBorder(0x404040))
            .cornerStyle(CornerStyle.ROUND_SMALL)
            .html("<body>x</body>")
            .build()) {
      w.onPageLoaded(
          _ -> {
            w.setTitleBar(TitleBar.SYSTEM);
            w.setCornerStyle(CornerStyle.DEFAULT);
            loaded.set(true);
            w.close();
          });
      w.run();
    }
    assertEquals(true, loaded.get());
  }

  @Test
  void titleBarOverlayIsAcceptedEverywhere() {
    final var loaded = new AtomicBoolean();
    try (var w =
        Webview.builder()
            .borderless(true)
            .titleBarOverlay(true)
            .backdrop(Backdrop.AUTO)
            .html("<body>x</body>")
            .build()) {
      w.onPageLoaded(
          _ -> {
            w.setTitleBarOverlay(false);
            w.setTitleBarOverlay(true);
            loaded.set(true);
            w.close();
          });
      w.run();
    }
    assertEquals(true, loaded.get());
  }
}
