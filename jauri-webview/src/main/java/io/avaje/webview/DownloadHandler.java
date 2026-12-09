package io.avaje.webview;

/**
 * Decides what happens with the files that a page downloads, for example to save them into a
 * folder of the app or to refuse some types. Set it with {@link
 * Webview.Builder#onDownload(DownloadHandler)}. Without one the web view behaves as it always did.
 */
@FunctionalInterface
public interface DownloadHandler {

  /**
   * Called on the UI thread when a download starts, so it must answer quickly.
   *
   * @param request what is downloaded
   * @return the decision, {@link DownloadDecision#defaultBehavior()} to leave it to the web view
   */
  DownloadDecision decide(DownloadRequest request);
}
