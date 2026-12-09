package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/** {@link Webview#onLoadFailed}: a page that cannot load is reported, a vetoed one is not. */
@Timeout(40)
class LoadFailedTest {

  /** A file that does not exist fails everywhere, without a network. */
  private static final String UNREACHABLE = "file:///definitely/not/here.html";

  @Test
  void anUnreachableServerIsReported() {
    final var failure = new AtomicReference<LoadFailure>();
    final var navigated = new AtomicBoolean();
    try (var w = Webview.builder().html("<body>start</body>").build()) {
      w.onLoadFailed(
          f -> {
            failure.set(f);
            w.close();
          });
      w.onPageLoaded(
          _ -> {
            if (navigated.compareAndSet(false, true)) {
              w.navigate(UNREACHABLE);
            }
          });
      w.run();
    }
    final var f = failure.get();
    assertNotNull(f, "onLoadFailed was not called");
    assertTrue(f.url().isEmpty() || f.url().startsWith("file:"), f.toString());
    assertTrue(f.code() != 0 || !f.description().isEmpty(), f.toString());
  }

  @Test
  void aVetoedNavigationIsNoFailure() {
    final var failures = new AtomicReference<>(0);
    final var vetoed = new AtomicBoolean();
    try (var w = Webview.builder().html("<body>start</body>").build()) {
      w.onNavigate(url -> !url.startsWith("file:"));
      w.onLoadFailed(_ -> failures.updateAndGet(n -> n + 1));
      w.onPageLoaded(
          _ -> {
            if (vetoed.compareAndSet(false, true)) {
              // navigate() is not checked by onNavigate, a script that sets location is
              w.eval("window.location.href = '" + UNREACHABLE + "'");
              Thread.ofPlatform()
                  .start(
                      () -> {
                        try {
                          Thread.sleep(2500);
                        } catch (final InterruptedException e) {
                          Thread.currentThread().interrupt();
                        }
                        w.close();
                      });
            }
          });
      w.run();
    }
    assertEquals(0, failures.get());
  }
}
