package io.avaje.webview;

/** What a page asks the user's permission for, see {@link PermissionHandler}. */
public enum Permission {
  /** The microphone. */
  MICROPHONE,
  /** The camera. Where a request asks for both, as WebKitGTK does, it is reported as this. */
  CAMERA,
  /** The location of the device. */
  GEOLOCATION,
  /** Notifications of the system. */
  NOTIFICATIONS,
  /** Reading the clipboard with {@code navigator.clipboard.readText()}. */
  CLIPBOARD_READ,
  /** Anything else the web view asks for. */
  OTHER
}
