package io.avaje.webview;

import java.nio.file.Path;
import java.util.List;

/**
 * Files that the user dropped on the page, see {@link Webview#onFileDrop(java.util.function.Consumer)}.
 *
 * @param paths the dropped files and folders as paths of the local file system
 * @param x the horizontal position of the pointer in the page in CSS pixels
 * @param y the vertical position of the pointer in the page in CSS pixels
 */
public record FileDrop(List<Path> paths, int x, int y) {}
