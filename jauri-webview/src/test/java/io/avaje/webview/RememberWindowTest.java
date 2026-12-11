package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(60)
class RememberWindowTest {

  private static Path file(Path dir, String id) {
    return dir.resolve(".jauri-webview").resolve("window-" + id + ".properties");
  }

  /**
   * A fresh data directory. WebView2 keeps its files locked for a moment after the window closed,
   * on Windows, so {@code @TempDir} could not delete it and failed the test. Cleaning up is left
   * to a best-effort attempt when the JVM ends.
   */
  private static Path dataDir() throws java.io.IOException {
    final var dir = Files.createTempDirectory("jauri-remember");
    Runtime.getRuntime()
        .addShutdownHook(
            new Thread(
                () -> {
                  try (var walk = Files.walk(dir)) {
                    walk.sorted(java.util.Comparator.reverseOrder())
                        .forEach(
                            p -> {
                              try {
                                Files.deleteIfExists(p);
                              } catch (final java.io.IOException ignored) {
                              }
                            });
                  } catch (final java.io.IOException ignored) {
                  }
                }));
    return dir;
  }

  @Test
  void sizeIsSavedOnCloseAndComesBack() throws Exception {
    final var dir = dataDir();
    try (var w =
        Webview.builder()
            .width(500)
            .height(400)
            .dataDirectory(dir)
            .rememberWindow("test")
            .html("<body>x</body>")
            .build()) {
      w.onPageLoaded(_ -> w.setSize(640, 480));
      w.onResize(
          size -> {
            if (Math.abs(size.width() - 640) <= 2) {
              w.close();
            }
          });
      w.run();
    }
    final var props = new Properties();
    try (var in = Files.newInputStream(file(dir, "test"))) {
      props.load(in);
    }
    final var savedWidth = Integer.parseInt(props.getProperty("width"));
    assertTrue(Math.abs(savedWidth - 640) <= 2, "saved width " + savedWidth);
    assertTrue(Math.abs(Integer.parseInt(props.getProperty("height")) - 480) <= 2);
    assertEquals("false", props.getProperty("maximized"));

    final var seen = new AtomicReference<String>();
    try (var w =
        Webview.builder()
            .width(500)
            .height(400)
            .dataDirectory(dir)
            .rememberWindow("test")
            .html("<body>x</body>")
            .build()) {
      w.onPageLoaded(
          _ ->
              w.evalResult("new Promise(r => setTimeout(() => r(window.innerWidth), 400))")
                  .whenComplete(
                      (v, e) -> {
                        seen.set(e != null ? e.toString() : v);
                        w.close();
                      }));
      w.run();
    }
    assertTrue(Math.abs(Integer.parseInt(seen.get()) - savedWidth) <= 2, "innerWidth " + seen.get());
  }

  @Test
  void nothingIsWrittenWhenItIsSwitchedOff() throws Exception {
    final var dir = dataDir();
    try (var w =
        Webview.builder().dataDirectory(dir).rememberWindow(false).html("<body>x</body>").build()) {
      w.onPageLoaded(_ -> w.close());
      w.run();
    }
    assertFalse(Files.exists(dir.resolve(".jauri-webview")));
  }

  @Test
  void aDamagedFileIsIgnored() throws Exception {
    final var dir = dataDir();
    Files.createDirectories(file(dir, "bad").getParent());
    Files.writeString(file(dir, "bad"), "width=lots\nheight=x\n");
    final var seen = new AtomicReference<WindowSize>();
    try (var w =
        Webview.builder()
            .width(500)
            .height(400)
            .dataDirectory(dir)
            .rememberWindow("bad")
            .html("<body>x</body>")
            .build()) {
      w.onPageLoaded(
          _ -> {
            seen.set(w.getSize());
            w.close();
          });
      w.run();
    }
    assertTrue(seen.get().width() > 0);
  }

  @Test
  void theStateIsWrittenWhileTheWindowIsStillOpen() throws Exception {
    final var dir = dataDir();
    final var written = new AtomicReference<Boolean>(false);
    try (var w =
        Webview.builder()
            .width(500)
            .height(400)
            .dataDirectory(dir)
            .rememberWindow("live")
            .html("<body>x</body>")
            .build()) {
      w.onPageLoaded(_ -> w.setSize(620, 470));
      w.onResize(
          size -> {
            if (Math.abs(size.width() - 620) > 2) {
              return;
            }
            // a window that is killed never closes: the file has to be there before that
            Thread.ofPlatform()
                .start(
                    () -> {
                      for (var i = 0; i < 50 && !Files.exists(file(dir, "live")); i++) {
                        try {
                          Thread.sleep(100);
                        } catch (final InterruptedException e) {
                          return;
                        }
                      }
                      written.set(Files.exists(file(dir, "live")));
                      w.close();
                    });
          });
      w.run();
    }
    assertTrue(written.get(), "no state file while the window was open");
    final var props = new Properties();
    try (var in = Files.newInputStream(file(dir, "live"))) {
      props.load(in);
    }
    assertTrue(Math.abs(Integer.parseInt(props.getProperty("width")) - 620) <= 2);
  }
}
