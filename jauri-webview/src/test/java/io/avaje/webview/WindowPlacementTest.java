package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Position, centering, always on top and resizing. Where {@link
 * Webview#isWindowPlacementSupported()} is {@code false} the calls do nothing and the position is
 * unknown; the calls must still be harmless.
 */
@Timeout(30)
class WindowPlacementTest {

  @Test
  void aWindowCanBePlacedWhereTheSystemAllowsIt() {
    final var moves = new CopyOnWriteArrayList<WindowPosition>();
    final var position = new AtomicReference<WindowPosition>();
    final var supported = Webview.isWindowPlacementSupported();
    try (var w = Webview.builder().width(400).height(300).html("<body>x</body>").build()) {
      w.onMoved(moves::add);
      w.onPageLoaded(
          _ -> {
            w.setAlwaysOnTop(true);
            w.setAlwaysOnTop(false);
            w.setResizable(false);
            w.setResizable(true);
            w.setPosition(120, 140);
            position.set(w.getPosition());
            w.center();
            w.close();
          });
      w.run();
    }
    if (supported) {
      assertEquals(new WindowPosition(120, 140), position.get());
      assertTrue(!moves.isEmpty(), "onMoved heard nothing");
      // the system may report where the window first appeared before the move
      assertTrue(
          moves.contains(new WindowPosition(120, 140)), "onMoved did not report the move: " + moves);
    } else {
      assertNull(position.get());
      assertTrue(moves.isEmpty());
    }
  }

  @Test
  void theCallsAreHarmlessBeforeThePageIsThere() {
    try (var w = Webview.builder().html("<body>x</body>").build()) {
      assertNotNull(w);
      w.setAlwaysOnTop(false);
      w.setResizable(true);
      w.onPageLoaded(_ -> w.close());
      w.run();
    }
  }
}
