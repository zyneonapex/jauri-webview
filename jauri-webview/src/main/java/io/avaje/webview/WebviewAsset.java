package io.avaje.webview;

import java.util.Map;
import java.util.Objects;

/**
 * The response to a {@link WebviewAssetRequest}.
 *
 * @param status the HTTP status, for example {@code 200}
 * @param contentType the MIME type, for example {@code text/html; charset=utf-8}
 * @param headers further response headers, for example {@code Content-Security-Policy}
 * @param body the content
 */
public record WebviewAsset(int status, String contentType, Map<String, String> headers, byte[] body) {

  /** Validates the response and copies the headers. */
  public WebviewAsset {
    if (status < 100 || status > 599) {
      throw new IllegalArgumentException("Invalid status " + status);
    }
    Objects.requireNonNull(contentType, "contentType");
    checkHeader(contentType);
    headers = headers == null ? Map.of() : Map.copyOf(headers);
    headers.forEach(
        (name, value) -> {
          checkHeader(name);
          checkHeader(value);
        });
    body = body == null ? new byte[0] : body;
  }

  /**
   * Rejects line breaks and NUL in header names and values, which would let a value inject further
   * headers.
   *
   * @param text a header name or value
   */
  private static void checkHeader(String text) {
    if (text == null || text.indexOf('\r') >= 0 || text.indexOf('\n') >= 0 || text.indexOf('\0') >= 0) {
      throw new IllegalArgumentException("Invalid header text: " + text);
    }
  }

  /**
   * A {@code 200 OK} response.
   *
   * @param contentType the MIME type
   * @param body the content
   * @return the response
   */
  public static WebviewAsset ok(String contentType, byte[] body) {
    return new WebviewAsset(200, contentType, Map.of(), body);
  }

  /**
   * An empty response with a status, for example {@code 404}.
   *
   * @param status the HTTP status
   * @return the response
   */
  public static WebviewAsset status(int status) {
    return new WebviewAsset(status, "text/plain", Map.of(), new byte[0]);
  }
}
