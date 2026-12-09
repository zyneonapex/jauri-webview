package io.avaje.webview;

import java.util.List;

/**
 * A choice of file types in a file dialog, like {@code Images (png, jpg)}.
 *
 * <pre>{@code
 * webview.openFile("Pick a picture", FileFilter.of("Images", "png", "jpg", "gif"));
 * }</pre>
 *
 * @param name what the dialog shows, for example {@code "Images"}
 * @param extensions the file name endings without the dot, for example {@code "png"}
 */
public record FileFilter(String name, List<String> extensions) {

  /** Copies the extensions and drops a leading dot or star from each. */
  public FileFilter {
    java.util.Objects.requireNonNull(name, "name");
    extensions =
        extensions.stream()
            .map(e -> e.startsWith("*.") ? e.substring(2) : e.startsWith(".") ? e.substring(1) : e)
            .filter(e -> !e.isBlank())
            .toList();
  }

  /**
   * A filter for some file endings.
   *
   * @param name what the dialog shows
   * @param extensions the file name endings, with or without the dot
   * @return the filter
   */
  public static FileFilter of(String name, String... extensions) {
    return new FileFilter(name, List.of(extensions));
  }
}
