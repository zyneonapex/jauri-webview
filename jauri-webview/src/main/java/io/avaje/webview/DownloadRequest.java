package io.avaje.webview;

/**
 * A file that the page is about to download, see {@link DownloadHandler}.
 *
 * @param url the address of the file, or an empty string when the system does not say
 * @param fileName the name the web view suggests, taken from the server or the address
 * @param mimeType the type of the file, or an empty string when the system does not say
 */
public record DownloadRequest(String url, String fileName, String mimeType) {}
