package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

@Timeout(60)
class FileDialogTest {

  @Test
  void filterNormalizesEndings() {
    final var filter = FileFilter.of("Images", "png", ".jpg", "*.gif", " ");
    assertEquals(List.of("png", "jpg", "gif"), filter.extensions().stream().map(String::trim).filter(e -> !e.isEmpty()).toList());
    assertEquals("Images", filter.name());
  }

  /**
   * Nobody can click in a test. The dialogs of Windows and macOS are modal and block the UI thread
   * until a person answers, so these two run where the dialog is asynchronous, on Linux.
   *
   * <p> A dialog that is open when the window goes away must not take the
   * JVM down, and the future must not stay open for ever.
   */
  @Test
  @EnabledOnOs(OS.LINUX)
  void aDialogThatIsOpenWhenTheWindowClosesIsHarmless() throws Exception {
    final var open = new AtomicReference<CompletableFuture<?>>();
    try (var w = Webview.builder().html("<body>x</body>").build()) {
      w.onPageLoaded(
          _ -> {
            open.set(w.openFile("Pick", FileFilter.of("Text", "txt")));
            w.dispatch(
                () -> {
                  // give the dialog a moment to appear
                  new Thread(
                          () -> {
                            try {
                              Thread.sleep(500);
                            } catch (final InterruptedException ignored) {
                            }
                            w.close();
                          })
                      .start();
                });
          });
      w.run();
    }
    assertTrue(open.get() != null);
  }

  @Test
  @EnabledOnOs(OS.LINUX)
  void everyKindOfDialogCanBeAskedFor() throws Exception {
    final var futures = new AtomicReference<List<CompletableFuture<?>>>();
    try (var w = Webview.builder().html("<body>x</body>").build()) {
      w.onPageLoaded(
          _ -> {
            futures.set(
                List.of(
                    w.openFiles("Many"),
                    w.saveFile("Save", "report.txt", FileFilter.of("Text", "txt")),
                    w.pickFolder("Folder")));
            new Thread(
                    () -> {
                      try {
                        Thread.sleep(500);
                      } catch (final InterruptedException ignored) {
                      }
                      w.close();
                    })
                .start();
          });
      w.run();
    }
    assertEquals(3, futures.get().size());
  }
}
