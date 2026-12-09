package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** The app decides about downloads, and permissions are an opt-in handler. */
@Timeout(60)
class DownloadTest {

  /** A name nobody else uses, so a download that escapes can be found and removed again. */
  private static final String NAME = "jauri-test-" + java.util.UUID.randomUUID() + ".txt";

  private static final String PAGE =
      "<body><a id=a download=\"" + NAME + "\" href=\"data:text/plain;base64,aGk=\">x</a></body>";

  private static void deleteTree(Path dir) throws java.io.IOException {
    try (var files = Files.walk(dir)) {
      files.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
    }
  }

  /** Loads the page, clicks the link, and waits until {@code done} or the wait runs out. */
  private static void clickAndWait(Webview w, java.util.function.BooleanSupplier done) {
    w.onPageLoaded(_ -> w.eval("document.getElementById('a').click()"));
    final var waiter =
        new Thread(
            () -> {
              final var end = System.nanoTime() + 20_000_000_000L;
              while (System.nanoTime() < end && !done.getAsBoolean()) {
                try {
                  Thread.sleep(100);
                } catch (final InterruptedException e) {
                  return;
                }
              }
              try {
                Thread.sleep(500); // let a cancelled download settle
              } catch (final InterruptedException ignored) {
              }
              w.close();
            });
    waiter.setDaemon(true);
    waiter.start();
    w.run();
  }

  @Test
  void theHandlerSeesTheDownloadAndChoosesTheFile() throws Exception {
    assumeTrue(Webview.isPermissionAndDownloadControlSupported());
    final var dir = Files.createTempDirectory("jauri-dl");
    final var target = dir.resolve("sub").resolve("mine.txt");
    final var seen = new AtomicReference<DownloadRequest>();
    try {
      try (var w =
        Webview.builder()
            .html(PAGE)
            .onDownload(
                r -> {
                  seen.set(r);
                  return DownloadDecision.saveTo(target);
                })
            .build()) {
        clickAndWait(w, () -> Files.exists(target) && target.toFile().length() >= 2);
      }
      assertNotNull(seen.get(), "the handler was not asked");
      assertEquals(NAME, seen.get().fileName());
      assertTrue(Files.exists(target), "the file was not saved");
      assertEquals("hi", Files.readString(target));
    } finally {
      deleteTree(dir);
    }
  }

  @Test
  void aCancelledDownloadWritesNothing() throws Exception {
    assumeTrue(Webview.isPermissionAndDownloadControlSupported());
    final var asked = new AtomicReference<DownloadRequest>();
    try (var w =
        Webview.builder()
            .html(PAGE)
            .onDownload(
                r -> {
                  asked.set(r);
                  return DownloadDecision.cancel();
                })
            .build()) {
      clickAndWait(w, () -> asked.get() != null);
    }
    final var leaked = Path.of(System.getProperty("user.home"), "Downloads", NAME);
    final var leakedExists = Files.exists(leaked);
    Files.deleteIfExists(leaked); // never leave anything in the downloads folder
    assertNotNull(asked.get(), "the handler was not asked");
    assertFalse(leakedExists, "the cancelled download was saved anyway");
  }

  @Test
  void aPermissionHandlerDoesNotChangeHowAPageLoads() {
    final var loaded = new AtomicReference<Boolean>(false);
    try (var w =
        Webview.builder()
            .html("<body>ok</body>")
            .onPermission((o, p) -> PermissionDecision.DEFAULT)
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
}
