package io.avaje.webview;

import java.nio.file.Path;
import org.jspecify.annotations.Nullable;

/**
 * What to do with a download, the answer of a {@link DownloadHandler}.
 *
 * @param action what happens
 * @param path where the file goes when the action is {@link Action#SAVE}, else {@code null}
 */
public record DownloadDecision(Action action, @Nullable Path path) {

  /** What happens with the download. */
  public enum Action {
    /** The web view does what it always does: it asks the user or saves into the downloads folder. */
    DEFAULT,
    /** The file is saved to the given path without asking. */
    SAVE,
    /** The download is cancelled. */
    CANCEL
  }

  /** Leaves it to the web view. */
  public static DownloadDecision defaultBehavior() {
    return new DownloadDecision(Action.DEFAULT, null);
  }

  /**
   * Saves the file to {@code path} without asking the user. An existing file is replaced.
   *
   * @param path the file to write, including its name
   */
  public static DownloadDecision saveTo(Path path) {
    return new DownloadDecision(Action.SAVE, java.util.Objects.requireNonNull(path, "path"));
  }

  /** Cancels the download. */
  public static DownloadDecision cancel() {
    return new DownloadDecision(Action.CANCEL, null);
  }
}
