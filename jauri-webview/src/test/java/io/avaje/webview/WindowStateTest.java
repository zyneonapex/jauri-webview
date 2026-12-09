package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * The window state: {@link Webview#getWindowState()}, the listeners for maximizing, and the
 * events that reach a borderless page. A machine without a window manager (the Linux CI under
 * xvfb) never maximizes a window, so the round trip only checks the listeners where the window
 * really changed.
 */
@Timeout(30)
class WindowStateTest {

  @Test
  void aNewWindowIsNormal() {
    final var state = new AtomicReference<WindowState>();
    try (var w = Webview.builder().html("<body>x</body>").build()) {
      w.onPageLoaded(
          _ -> {
            state.set(w.getWindowState());
            w.close();
          });
      w.run();
    }
    assertEquals(WindowState.NORMAL, state.get());
  }

  @Test
  void listenersHearAMaximizeAndARestoreWhereTheWindowReallyChanges() {
    final List<String> heard = new CopyOnWriteArrayList<>();
    final var maximizedByTheSystem = new AtomicReference<>(false);
    try (var w = Webview.builder().width(500).height(400).html("<body>x</body>").build()) {
      w.onMaximized(() -> heard.add("maximized"));
      w.onUnmaximized(() -> heard.add("unmaximized"));
      w.onWindowState(s -> heard.add(s.name()));
      w.onPageLoaded(
          _ -> {
            w.maximizeWindow();
            Thread.ofPlatform()
                .start(
                    () -> {
                      final var end = System.nanoTime() + 3_000_000_000L;
                      while (System.nanoTime() < end && !w.isMaximized()) {
                        sleep(50);
                      }
                      maximizedByTheSystem.set(w.isMaximized());
                      if (maximizedByTheSystem.get()) {
                        sleep(300);
                        w.unmaximizeWindow();
                        final var end2 = System.nanoTime() + 3_000_000_000L;
                        while (System.nanoTime() < end2 && w.isMaximized()) {
                          sleep(50);
                        }
                        sleep(300);
                      }
                      w.close();
                    });
          });
      w.run();
    }
    if (maximizedByTheSystem.get()) {
      assertEquals(
          List.of("MAXIMIZED", "maximized", "NORMAL", "unmaximized"),
          List.copyOf(heard),
          "state change first, then the maximize listeners");
    } else {
      assertTrue(heard.isEmpty(), "nothing is reported for a window that did not change: " + heard);
    }
  }

  @Test
  void borderlessPagesGetTheStateAsAttributesAndEvents() {
    final var result = new AtomicReference<String>("never called");
    final var page =
        """
        <html><body><script>
          var w = window.jauri.window;
          var seen = [];
          w.onStateChange(function(s) { seen.push(s); });
          w.onMaximizeChange(function(m) { seen.push('max:' + m); });
          // the native side calls this when the state changes
          w.__state__('maximized', true);
          w.__state__('maximized', true);
          w.__state__('normal', false);
          var html = document.documentElement;
          window.done(seen.join(',') + '|' + html.getAttribute('data-window-state') + '|'
              + html.getAttribute('data-window-maximized') + '|' + typeof w.state);
        </script></body></html>
        """;
    try (var w = Webview.builder().borderless(true).html(page).build()) {
      w.bind(
          "done",
          req -> {
            result.set(req.replaceAll("[\\[\\]\"]", ""));
            w.close();
            return "null";
          });
      w.run();
    }
    assertEquals(
        "maximized,max:true,normal,max:false|normal|false|function", result.get());
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (final InterruptedException e) {
      Thread.currentThread().interrupt();
    }
  }
}
