package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(value = 30, unit = TimeUnit.SECONDS)
class AsyncAndAssetsIntegrationTest {

  @Test
  void asyncBindingResolvesAndRejects() {
    final var report = new AtomicReference<String>();

    try (var w = Webview.builder().build()) {
      w.bindAsync(
          "slow",
          args ->
              CompletableFuture.supplyAsync(
                  () -> {
                    try {
                      Thread.sleep(50);
                    } catch (final InterruptedException e) {
                      Thread.currentThread().interrupt();
                    }
                    return args;
                  },
                  r -> Thread.ofVirtual().start(r)));
      w.bindAsync(
          "refuse",
          _ ->
              CompletableFuture.failedFuture(
                  new WebviewBindingException("{\"status\":404,\"message\":\"nope\"}")));
      w.bind(
          "report",
          args -> {
            report.set(args);
            w.dispatch(w::close);
            return "null";
          });
      w.setHTML(
          """
          <script>
          (async () => {
            const echoed = await window.slow(1, "ä");
            let rejected;
            try { await window.refuse(); } catch (e) { rejected = e; }
            window.report(echoed, rejected);
          })();
          </script>""");
      w.run();
    }
    assertEquals("[[1,\"\\u00e4\"],{\"status\":404,\"message\":\"nope\"}]", report.get());
  }

  @Test
  void appSchemeServesPagesWithHeaders() {
    assumeTrue(Webview.assetsSupported());
    final var report = new AtomicReference<String>();
    final var csp = Map.of("Content-Security-Policy", "default-src 'self'; script-src 'self'");
    final WebviewAssetHandler handler =
        request ->
            switch (request.path()) {
              case "/index.html" ->
                  new WebviewAsset(
                      200,
                      "text/html; charset=utf-8",
                      csp,
                      bytes(
                          "<link rel=\"stylesheet\" href=\"/app.css\"><script>window.inline = true;</script>"
                              + "<script src=\"/app.js\"></script>"));
              case "/app.css" ->
                  new WebviewAsset(
                      200, "text/css; charset=utf-8", csp, bytes("body { margin-left: 7px; }"));
              case "/app.js" ->
                  new WebviewAsset(
                      200,
                      "text/javascript",
                      csp,
                      bytes(
                          """
                          (async () => {
                            const data = await (await fetch('/data.json')).json();
                            const missing = (await fetch('/missing.txt')).status;
                            window.report(location.origin, window.isSecureContext,
                              window.inline === true, data.value, missing,
                              getComputedStyle(document.body).marginLeft);
                          })();"""));
              case "/data.json" -> WebviewAsset.ok("application/json", bytes("{\"value\":\"ü\"}"));
              default -> null;
            };

    try (var w = Webview.builder().assets("testapp", handler).build()) {
      w.bind(
          "report",
          args -> {
            report.set(args);
            w.dispatch(w::close);
            return "null";
          });
      w.navigate(Webview.assetOrigin("testapp") + "/index.html");
      w.run();
    }
    final var origin = Webview.assetOrigin("testapp");
    // Whether WKWebView counts custom schemes as a secure context isn't asserted on macOS.
    final var secure =
        System.getProperty("os.name", "").toLowerCase().contains("mac")
            ? report.get().split(",")[1]
            : "true";
    assertEquals(
        "[\"" + origin + "\"," + secure + ",false,\"\\u00fc\",404,\"7px\"]", report.get());
  }

  @Test
  void dataDirectoryKeepsLocalStorage(@TempDir Path directory) throws Exception {
    assumeTrue(Webview.assetsSupported());
    assumeTrue(!System.getProperty("os.name", "").toLowerCase().contains("mac"));
    final var report = new AtomicReference<String>();
    final WebviewAssetHandler handler =
        request ->
            switch (request.path()) {
              case "/index.html" ->
                  WebviewAsset.ok("text/html", bytes("<script src=\"/app.js\"></script>"));
              case "/app.js" ->
                  WebviewAsset.ok(
                      "text/javascript",
                      bytes("localStorage.setItem('k', 'v'); window.report(localStorage.getItem('k'));"));
              default -> null;
            };

    final var existingBrowsers = webView2Children().toList();
    try (var w =
        Webview.builder()
            .enableDeveloperTools(true)
            .dataDirectory(directory)
            .assets("datatest", handler)
            .build()) {
      // The private profile starts its own browser. Other tests may still have a browser exiting.
      final var browserExit =
          CompletableFuture.allOf(
              webView2Children()
                  .filter(browser -> !existingBrowsers.contains(browser))
                  .flatMap(browser -> Stream.concat(Stream.of(browser), browser.descendants()))
                  .map(ProcessHandle::onExit)
                  .toArray(CompletableFuture<?>[]::new));
      w.bind(
          "report",
          args -> {
            report.set(args);
            w.openDevTools();
            w.dispatch(w::close);
            return "null";
          });
      w.navigate(Webview.assetOrigin("datatest") + "/index.html");
      w.run();
      // WebView2 releases the profile asynchronously. Wait before JUnit removes the temp directory.
      browserExit.get(20, TimeUnit.SECONDS);
    }
    assertEquals("[\"v\"]", report.get());
    // WebKitGTK writes "storage" next to our "cache" folder, WebView2 its "EBWebView" folder.
    try (var files = Files.list(directory)) {
      assertTrue(
          files.anyMatch(p -> !p.getFileName().toString().equals("cache")),
          "no browser data in the data directory");
    } catch (final java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static Stream<ProcessHandle> webView2Children() {
    if (!System.getProperty("os.name").startsWith("Windows")) {
      return Stream.empty();
    }
    return ProcessHandle.current().children()
        .filter(child -> child.info().command()
            .map(command -> Path.of(command).getFileName().toString().equalsIgnoreCase("msedgewebview2.exe"))
            .orElse(false));
  }

  @Test
  void reservedSchemesAreRefused() {
    assertThrows(IllegalArgumentException.class, () -> Webview.assetOrigin("https"));
    assertThrows(IllegalArgumentException.class, () -> Webview.assetOrigin("Bad_Scheme"));
    assertEquals("ok-1", WebviewUtil.checkScheme("ok-1"));
  }

  private static byte[] bytes(String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }
}
