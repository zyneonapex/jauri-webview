package io.avaje.webview;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Map;
import org.junit.jupiter.api.Test;

/** Regression tests for the parsing and escaping of the bridge. */
class BridgeHardeningTest {

  @Test
  void jsonGet_ignoresBracketsInsideStrings() {
    final var message = "{\"id\":\"1\",\"method\":\"m\",\"params\":[\"a]b\",\"[x\",{\"k\":\"}\"}]}";
    assertEquals("[\"a]b\",\"[x\",{\"k\":\"}\"}]", WebviewBase.jsonGet(message, "params"));
  }

  @Test
  void jsonGet_survivesTruncatedEscape() {
    assertEquals("ab\\", WebviewBase.jsonGet("{\"id\":\"ab\\", "id"));
    assertEquals("[\"a\\", WebviewBase.jsonGet("{\"params\":[\"a\\", "params"));
  }

  @Test
  void jsonEscape_escapesControlCharacters() {
    assertEquals("\\u0001\\u001f", WebviewUtil.jsonEscape("\u0001\u001f"));
  }

  @Test
  void exceptionStack_keepsLastCharacter() {
    final var stack = WebviewUtil.getExceptionStack(new IllegalStateException("boom"));
    assertFalse(stack.endsWith("\n"));
    assertEquals(")", stack.substring(stack.length() - 1));
  }

  @Test
  void asset_rejectsHeaderInjection() {
    assertThrows(
        IllegalArgumentException.class,
        () -> new WebviewAsset(200, "text/html", Map.of("X-A", "b\r\nSet-Cookie: c=d"), null));
    assertThrows(IllegalArgumentException.class, () -> WebviewAsset.ok("text/html\nX: y", null));
  }
}
