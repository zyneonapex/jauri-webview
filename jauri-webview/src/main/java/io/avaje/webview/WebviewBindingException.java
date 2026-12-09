package io.avaje.webview;

/**
 * Rejects the JavaScript {@code Promise} of a binding call with a chosen JSON value instead of a
 * stack trace, for example {@code {"status":404,"message":"Not found"}}.
 *
 * <p>Throw it from a {@link WebviewBinding}, or complete the stage of an {@link
 * AsyncWebviewBinding} exceptionally with it. It is an expected outcome, so the bridge does not
 * log it.
 */
public class WebviewBindingException extends RuntimeException {

  /** Constant {@code serialVersionUID}. */
  private static final long serialVersionUID = 1L;

  private final String json;

  /**
   * Creates a rejection.
   *
   * @param json the JSON-encoded value the Promise is rejected with
   */
  public WebviewBindingException(String json) {
    super(json, null, false, false);
    this.json = json;
  }

  /** @return the JSON-encoded value the Promise is rejected with */
  public String json() {
    return json;
  }
}
