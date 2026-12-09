package io.avaje.webview;

/**
 * Decides what a page may do that needs permission, such as using the camera. Set it with {@link
 * Webview.Builder#onPermission(PermissionHandler)}. Without one the web view behaves as it always
 * did.
 */
@FunctionalInterface
public interface PermissionHandler {

  /**
   * Called on the UI thread when a page asks, so it must answer quickly.
   *
   * @param origin the address of the page that asks
   * @param permission what it asks for
   * @return the decision, {@link PermissionDecision#DEFAULT} to leave it to the web view
   */
  PermissionDecision decide(String origin, Permission permission);
}
