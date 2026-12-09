package io.avaje.webview;

/**
 * Where the window is on the screen, see {@link Webview#getPosition()}.
 *
 * @param x the left edge of the window in pixels, in the coordinates of the screen
 * @param y the top edge of the window in pixels, in the coordinates of the screen
 */
public record WindowPosition(int x, int y) {}
