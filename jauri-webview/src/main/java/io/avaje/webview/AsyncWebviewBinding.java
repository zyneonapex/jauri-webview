package io.avaje.webview;

import java.util.concurrent.CompletionStage;

import org.jspecify.annotations.Nullable;

/**
 * An asynchronous callback for a function bound with {@link Webview#bindAsync(String,
 * AsyncWebviewBinding)}.
 *
 * <p>{@code apply} runs on the UI thread, so it should only start the work (for example on a
 * virtual thread) and return the pending stage. The JavaScript {@code Promise} settles when the
 * stage completes, from whatever thread completes it.
 */
@FunctionalInterface
public interface AsyncWebviewBinding {

  /**
   * Starts processing a call from the webview's JavaScript context.
   *
   * @param jsonArgs the JSON-encoded array of arguments passed from JavaScript
   * @return a stage completing with the JSON-encoded result ({@code null} or {@code "null"} for
   *     none). Completing exceptionally rejects the Promise: with the JSON value of a {@link
   *     WebviewBindingException}, otherwise with the stack trace as string. Returning {@code null}
   *     resolves the Promise with {@code null} at once.
   * @throws Throwable rejects the Promise like an exceptionally completed stage
   */
  @Nullable
  CompletionStage<@Nullable String> apply(String jsonArgs) throws Throwable;
}
