package io.avaje.webview;

/**
 * A request for a file of an app scheme, see {@link WebviewAssetHandler}.
 *
 * @param method the HTTP method, usually {@code GET}
 * @param uri the full URI, for example {@code app://localhost/assets/index.js}, or {@code
 *     https://app.localhost/assets/index.js} on Windows
 * @param path the decoded path of the URI, starting with {@code /}
 */
public record WebviewAssetRequest(String method, String uri, String path) {}
