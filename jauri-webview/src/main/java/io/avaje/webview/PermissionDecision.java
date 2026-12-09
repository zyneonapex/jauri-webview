package io.avaje.webview;

/** The answer of a {@link PermissionHandler}. */
public enum PermissionDecision {
  /** Let the page have it, without asking the user. */
  ALLOW,
  /** Refuse, without asking the user. */
  DENY,
  /** Leave it to the web view, which asks the user or applies its own rule. */
  DEFAULT
}
