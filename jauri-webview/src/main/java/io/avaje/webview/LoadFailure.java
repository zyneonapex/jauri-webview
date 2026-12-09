package io.avaje.webview;

/**
 * A page that could not be loaded, see {@link Webview#onLoadFailed(java.util.function.Consumer)}.
 *
 * @param url the address that failed, or an empty string when the system does not say
 * @param code the error code of the platform: the {@code WebErrorStatus} of WebView2, the code of
 *     the GLib error of WebKitGTK or of the {@code NSError} of WKWebView
 * @param description what the platform says went wrong, or an empty string
 */
public record LoadFailure(String url, int code, String description) {}
