package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * WebKitGTK ignores a user agent that breaks RFC 7231 and keeps its own. These are the values that
 * were tried on a real WebKitGTK 6: the first group is used as set, the second one is not.
 */
class UserAgentValidityTest {

  @Test
  void valuesWebKitGtkAccepts() {
    for (final var ua :
        new String[] {
          "builder-agent/1.0",
          "Zyneon/1.0",
          "agent/1.0 (x)",
          "Zyneon-NEXApp/1.0",
          "Zyneon-NEXApp/1.0 (LINUX)",
          "NEXApp/1.0",
          "Foo Bar",
          "Mozilla/5.0 (X11; Ubuntu; Linux x86_64) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/60.5 Safari/605.1.15"
        }) {
      assertTrue(WebviewBase.isValidUserAgent(ua), ua);
    }
  }

  @Test
  void valuesWebKitGtkIgnores() {
    for (final var ua :
        new String[] {
          "Zyneon/NEXApp/1.0",
          "Zyneon/NEXApp/1.0 (LINUX)",
          "zyneon/nexapp/1.0",
          "a/b/1.0",
          "",
          "agent/ (x",
          "bad\u001bagent/1.0"
        }) {
      assertFalse(WebviewBase.isValidUserAgent(ua), ua);
    }
  }
}
