package io.avaje.webview;

import org.jspecify.annotations.Nullable;

/**
 * Serves the pages and files of an app scheme registered with {@link
 * Webview.Builder#assets(String, WebviewAssetHandler)}, without any HTTP server.
 *
 * <p>The handler runs on the UI thread for every request of the scheme, so it should answer
 * quickly, for example from the classpath or from memory.
 */
@FunctionalInterface
public interface WebviewAssetHandler {

  /**
   * Answers one request.
   *
   * @param request the method, URI and path of the request
   * @return the response, or {@code null} for {@code 404 Not Found}
   * @throws Exception answered with {@code 500 Internal Server Error}
   */
  @Nullable
  WebviewAsset handle(WebviewAssetRequest request) throws Exception;
}
