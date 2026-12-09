package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.EnumSet;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class BackdropTest {

  private static final EnumSet<Backdrop> WINDOWS_MATERIALS =
      EnumSet.of(Backdrop.MICA, Backdrop.MICA_ALT, Backdrop.ACRYLIC);
  private static final EnumSet<Backdrop> MAC_MATERIALS =
      EnumSet.of(
          Backdrop.SIDEBAR,
          Backdrop.WINDOW_BACKGROUND,
          Backdrop.UNDER_WINDOW,
          Backdrop.HUD,
          Backdrop.POPOVER);

  @Test
  void platformMatchesTheOperatingSystem() {
    final var os = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
    final var expected =
        os.contains("win")
            ? Platform.WINDOWS
            : os.contains("mac") ? Platform.MACOS : os.contains("linux") ? Platform.LINUX : Platform.OTHER;
    assertEquals(expected, Webview.platform());
  }

  @Test
  void noneAndAutoAreAlwaysSupported() {
    assertTrue(Webview.isBackdropSupported(Backdrop.NONE));
    assertTrue(Webview.isBackdropSupported(Backdrop.AUTO));
  }

  @Test
  void materialsBelongToTheirPlatform() {
    final var platform = Webview.platform();
    for (final var backdrop : MAC_MATERIALS) {
      assertEquals(
          platform == Platform.MACOS, Webview.isBackdropSupported(backdrop), backdrop.name());
    }
    for (final var backdrop : WINDOWS_MATERIALS) {
      if (platform != Platform.WINDOWS) {
        assertFalse(Webview.isBackdropSupported(backdrop), backdrop.name());
      }
    }
  }

  @Test
  void micaAltAndAcrylicNeedAtLeastMica() {
    if (Webview.isBackdropSupported(Backdrop.MICA_ALT)) {
      assertTrue(Webview.isBackdropSupported(Backdrop.MICA));
    }
    if (Webview.isBackdropSupported(Backdrop.ACRYLIC)) {
      assertTrue(Webview.isBackdropSupported(Backdrop.MICA));
    }
  }

  @Test
  void bestBackdropIsSupportedOrNone() {
    final var best = WebviewUtil.bestBackdrop();
    assertTrue(best == Backdrop.NONE || Webview.isBackdropSupported(best), best.name());
    assertNotEquals(Backdrop.AUTO, best);
  }

  @Test
  void firstSupportedWishWins() {
    // every platform draws one of the two, or none at all
    final var picked = WebviewUtil.pickBackdrop(Backdrop.MICA, Backdrop.WINDOW_BACKGROUND);
    switch (Webview.platform()) {
      case MACOS -> assertEquals(Backdrop.WINDOW_BACKGROUND, picked);
      case WINDOWS ->
          assertEquals(
              Webview.isBackdropSupported(Backdrop.MICA) ? Backdrop.MICA : Backdrop.NONE, picked);
      default -> assertEquals(Backdrop.NONE, picked);
    }
  }

  @Test
  void autoStandsForTheBestAndIsSkippedWithoutOne() {
    assertEquals(WebviewUtil.bestBackdrop(), WebviewUtil.pickBackdrop(Backdrop.AUTO));
    if (WebviewUtil.bestBackdrop() == Backdrop.NONE) {
      // AUTO has nothing to offer here, so the next wish counts
      assertEquals(Backdrop.NONE, WebviewUtil.pickBackdrop(Backdrop.AUTO, Backdrop.NONE));
    }
  }

  @Test
  void plainNoneEndsTheSearch() {
    assertEquals(Backdrop.NONE, WebviewUtil.pickBackdrop(Backdrop.NONE, Backdrop.MICA));
    assertEquals(Backdrop.NONE, WebviewUtil.pickBackdrop(Backdrop.NONE));
  }

  @Test
  void attributeValueIsLowerCaseWithHyphens() {
    assertEquals("mica", Backdrop.MICA.attributeValue());
    assertEquals("mica-alt", Backdrop.MICA_ALT.attributeValue());
    assertEquals("window-background", Backdrop.WINDOW_BACKGROUND.attributeValue());
  }

  @Test
  void nullIsRejected() {
    assertThrows(NullPointerException.class, () -> Webview.isBackdropSupported(null));
    assertThrows(NullPointerException.class, () -> Webview.builder().backdrop(null));
    assertThrows(
        NullPointerException.class,
        () -> WebviewUtil.pickBackdrop(Backdrop.MICA, (Backdrop) null));
  }

  @Test
  void everyBackdropBuildsAndCloses() {
    for (final var backdrop : Backdrop.values()) {
      try (var w = Webview.builder().backdrop(backdrop).html("<body></body>").build()) {
        w.onPageLoaded(_ -> w.close());
        w.run();
      }
    }
  }

  @Test
  void aListOfWishesBuilds() {
    try (var w =
        Webview.builder()
            .backdrop(Backdrop.MICA_ALT, Backdrop.MICA, Backdrop.WINDOW_BACKGROUND)
            .html("<body></body>")
            .build()) {
      w.onPageLoaded(_ -> w.close());
      w.run();
    }
  }

  @Test
  void backdropCanChangeAtRuntime() {
    final var done = new AtomicBoolean();
    try (var w = Webview.builder().backdrop(Backdrop.AUTO).html("<body></body>").build()) {
      w.onPageLoaded(
          _ -> {
            w.setBackdrop(Backdrop.ACRYLIC);
            w.setBackdrop(Backdrop.MICA_ALT, Backdrop.MICA, Backdrop.UNDER_WINDOW);
            w.setBackdrop(Backdrop.NONE);
            w.setBackdrop(Backdrop.AUTO);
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
  void backdropAlongsideTransparentDoesNotClash() {
    try (var w =
        Webview.builder().transparent(true).backdrop(Backdrop.AUTO).html("<body></body>").build()) {
      w.onPageLoaded(_ -> w.close());
      w.run();
    }
  }

  @Test
  void pageSeesTheMaterialInDataBackdrop() {
    final var picked = WebviewUtil.pickBackdrop(Backdrop.AUTO);
    final var seen = new AtomicReference<String>();
    try (var w = Webview.builder().backdrop(Backdrop.AUTO).html("<body></body>").build()) {
      w.onPageLoaded(
          _ ->
              w.evalResult("document.documentElement.getAttribute('data-backdrop')")
                  .whenComplete(
                      (value, error) -> {
                        seen.set(error != null ? error.toString() : value);
                        w.close();
                      }));
      w.run();
    }
    final var expected = picked == Backdrop.NONE ? "null" : "\"" + picked.attributeValue() + "\"";
    assertEquals(expected, seen.get());
  }

  @Test
  void dataBackdropFollowsRuntimeChanges() {
    final var seen = new AtomicReference<String>();
    final var step = new java.util.concurrent.atomic.AtomicInteger();
    try (var w = Webview.builder().html("<body></body>").build()) {
      w.onPageLoaded(
          _ -> {
            if (step.incrementAndGet() == 1) {
              w.setBackdrop(Backdrop.AUTO);
              w.setHTML("<body>second</body>");
              return;
            }
            w.evalResult("document.documentElement.getAttribute('data-backdrop')")
                .whenComplete(
                    (value, error) -> {
                      seen.set(error != null ? error.toString() : value);
                      w.close();
                    });
          });
      w.run();
    }
    final var picked = WebviewUtil.pickBackdrop(Backdrop.AUTO);
    assertEquals(
        picked == Backdrop.NONE ? "null" : "\"" + picked.attributeValue() + "\"", seen.get());
  }
}
