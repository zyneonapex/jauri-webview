package io.avaje.webview.linux;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import io.avaje.webview.FileFilter;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.jspecify.annotations.Nullable;

/**
 * The file chooser of GTK, {@code GtkFileDialog}, which needs GTK 4.10. It is asynchronous: the
 * dialog is shown at once and a callback delivers the choice later, on the GTK thread. The symbols
 * are looked up when a dialog is asked for, so an older GTK only loses the dialogs and nothing
 * else.
 */
final class LinuxFileDialog {

  /** What the dialog asks for. */
  enum Kind {
    OPEN,
    OPEN_MANY,
    SAVE,
    FOLDER
  }

  /**
   * A dialog that is open. {@code parent} and {@code cancellable} are addresses, the cancellable
   * is a reference this class owns until the dialog is answered or cancelled.
   */
  private record Pending(
      Kind kind, long parent, MemorySegment cancellable, Consumer<List<Path>> done) {}

  private static final Linker LINKER = Linker.nativeLinker();
  private static final SymbolLookup LOOKUP =
      SymbolLookup.libraryLookup("libgtk-4.so.1", Arena.global())
          .or(SymbolLookup.libraryLookup("libgio-2.0.so.0", Arena.global()))
          .or(SymbolLookup.libraryLookup("libglib-2.0.so.0", Arena.global()))
          .or(SymbolLookup.libraryLookup("libgobject-2.0.so.0", Arena.global()));

  private static final Map<Long, Pending> PENDING = new ConcurrentHashMap<>();
  private static final AtomicLong IDS = new AtomicLong();

  /** The one callback for every dialog: {@code void(GObject* source, GAsyncResult*, gpointer)}. */
  private static volatile MemorySegment callbackStub;

  private LinuxFileDialog() {}

  private static MethodHandle handle(String symbol, FunctionDescriptor descriptor) {
    return LINKER.downcallHandle(
        LOOKUP
            .find(symbol)
            .orElseThrow(() -> new UnsatisfiedLinkError("Symbol not found: " + symbol)),
        descriptor);
  }

  /**
   * Shows the dialog.
   *
   * @param parent the {@code GtkWindow*} it belongs to
   * @param kind what to ask for
   * @param title the title, or {@code null}
   * @param directory the folder to start in, or {@code null}
   * @param suggestedName the file name for a save dialog, or {@code null}
   * @param filters the file types, may be empty
   * @param done receives the choice, empty for a cancel, on the GTK thread
   */
  static void show(
      MemorySegment parent,
      Kind kind,
      @Nullable String title,
      @Nullable Path directory,
      @Nullable String suggestedName,
      List<FileFilter> filters,
      Consumer<List<Path>> done) {
    try (var a = Arena.ofConfined()) {
      final var dialog =
          (MemorySegment)
              handle("gtk_file_dialog_new", FunctionDescriptor.of(ADDRESS)).invokeExact();
      if (title != null) {
        final var _ =
            handle("gtk_file_dialog_set_title", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS))
                .invoke(dialog, a.allocateFrom(title));
      }
      if (directory != null) {
        final var folder =
            (MemorySegment)
                handle("g_file_new_for_path", FunctionDescriptor.of(ADDRESS, ADDRESS))
                    .invoke(a.allocateFrom(directory.toAbsolutePath().toString()));
        handle("gtk_file_dialog_set_initial_folder", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS))
            .invoke(dialog, folder);
        GLib.gObjectUnref(folder);
      }
      if (kind == Kind.SAVE && suggestedName != null) {
        handle("gtk_file_dialog_set_initial_name", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS))
            .invoke(dialog, a.allocateFrom(suggestedName));
      }
      if (!filters.isEmpty() && kind != Kind.FOLDER) {
        setFilters(a, dialog, filters);
      }
      final var id = IDS.incrementAndGet();
      // Lets the window take the dialog down with it
      final var cancellable =
          (MemorySegment) handle("g_cancellable_new", FunctionDescriptor.of(ADDRESS)).invokeExact();
      PENDING.put(id, new Pending(kind, parent.address(), cancellable, done));
      final var open =
          switch (kind) {
            case OPEN -> "gtk_file_dialog_open";
            case OPEN_MANY -> "gtk_file_dialog_open_multiple";
            case SAVE -> "gtk_file_dialog_save";
            case FOLDER -> "gtk_file_dialog_select_folder";
          };
      handle(open, FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS))
          .invoke(dialog, parent, cancellable, callback(), MemorySegment.ofAddress(id));
      // The running dialog holds its own reference
      GLib.gObjectUnref(dialog);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Cancels the dialogs that belong to a window that is going away, and answers them with no file.
   * A dialog that outlives its parent window is not safe: GTK answers it later, against a window
   * that is gone.
   *
   * @param parent the {@code GtkWindow*} that is about to be destroyed
   */
  static void cancelFor(MemorySegment parent) {
    for (final var entry : PENDING.entrySet()) {
      final var pending = entry.getValue();
      if (pending.parent() != parent.address() || !PENDING.remove(entry.getKey(), pending)) {
        continue;
      }
      try {
        handle("g_cancellable_cancel", FunctionDescriptor.ofVoid(ADDRESS))
            .invoke(pending.cancellable());
        GLib.gObjectUnref(pending.cancellable());
      } catch (final Throwable t) {
        System.getLogger(LinuxFileDialog.class.getName())
            .log(System.Logger.Level.ERROR, "A file dialog could not be cancelled", t);
      }
      try {
        pending.done().accept(List.of());
      } catch (final Throwable t) {
        System.getLogger(LinuxFileDialog.class.getName())
            .log(System.Logger.Level.ERROR, "A file dialog listener failed", t);
      }
    }
  }

  private static void setFilters(Arena a, MemorySegment dialog, List<FileFilter> filters)
      throws Throwable {
    final var filterType =
        (long) handle("gtk_file_filter_get_type", FunctionDescriptor.of(JAVA_LONG)).invokeExact();
    final var store =
        (MemorySegment)
            handle("g_list_store_new", FunctionDescriptor.of(ADDRESS, JAVA_LONG))
                .invokeExact(filterType);
    MemorySegment first = null;
    for (final var filter : filters) {
      final var gtkFilter =
          (MemorySegment) handle("gtk_file_filter_new", FunctionDescriptor.of(ADDRESS)).invokeExact();
      handle("gtk_file_filter_set_name", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS))
          .invoke(gtkFilter, a.allocateFrom(filter.name()));
      for (final var ext : filter.extensions()) {
        handle("gtk_file_filter_add_suffix", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS))
            .invoke(gtkFilter, a.allocateFrom(ext));
      }
      handle("g_list_store_append", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS))
          .invoke(store, gtkFilter);
      if (first == null) {
        first = gtkFilter; // kept alive by the store
      } else {
        GLib.gObjectUnref(gtkFilter);
      }
    }
    handle("gtk_file_dialog_set_filters", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS))
        .invoke(dialog, store);
    handle("gtk_file_dialog_set_default_filter", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS))
        .invoke(dialog, first);
    GLib.gObjectUnref(first);
    GLib.gObjectUnref(store);
  }

  private static MemorySegment callback() throws ReflectiveOperationException {
    var stub = callbackStub;
    if (stub == null) {
      synchronized (LinuxFileDialog.class) {
        stub = callbackStub;
        if (stub == null) {
          final var target =
              MethodHandles.lookup()
                  .findStatic(
                      LinuxFileDialog.class,
                      "onChosen",
                      MethodType.methodType(
                          void.class, MemorySegment.class, MemorySegment.class, MemorySegment.class));
          stub =
              LINKER.upcallStub(
                  target, FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS), Arena.global());
          callbackStub = stub;
        }
      }
    }
    return stub;
  }

  /** Called by GTK when the user is done. */
  @SuppressWarnings("unused")
  private static void onChosen(MemorySegment dialog, MemorySegment result, MemorySegment data) {
    final var pending = PENDING.remove(data.address());
    if (pending == null) {
      return;
    }
    try {
      GLib.gObjectUnref(pending.cancellable());
    } catch (final Throwable ignored) {
    }
    var paths = List.<Path>of();
    try (var a = Arena.ofConfined()) {
      final var finish =
          switch (pending.kind()) {
            case OPEN -> "gtk_file_dialog_open_finish";
            case OPEN_MANY -> "gtk_file_dialog_open_multiple_finish";
            case SAVE -> "gtk_file_dialog_save_finish";
            case FOLDER -> "gtk_file_dialog_select_folder_finish";
          };
      final var error = a.allocate(ADDRESS);
      final var chosen =
          (MemorySegment)
              handle(finish, FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS))
                  .invokeExact(dialog, result, error);
      if (chosen.address() != 0) {
        paths = pending.kind() == Kind.OPEN_MANY ? listPaths(chosen) : List.of(path(chosen));
        GLib.gObjectUnref(chosen);
      } else {
        final var gError = error.get(ADDRESS, 0);
        if (gError.address() != 0) {
          // Cancelled or failed, either way there is no file
          handle("g_error_free", FunctionDescriptor.ofVoid(ADDRESS)).invoke(gError);
        }
      }
    } catch (final Throwable t) {
      System.getLogger(LinuxFileDialog.class.getName())
          .log(System.Logger.Level.ERROR, "The file dialog failed", t);
    }
    try {
      pending.done().accept(paths);
    } catch (final Throwable t) {
      System.getLogger(LinuxFileDialog.class.getName())
          .log(System.Logger.Level.ERROR, "A file dialog listener failed", t);
    }
  }

  private static List<Path> listPaths(MemorySegment model) throws Throwable {
    final var count =
        (int)
            handle("g_list_model_get_n_items", FunctionDescriptor.of(JAVA_INT, ADDRESS))
                .invokeExact(model);
    final var result = new ArrayList<Path>(count);
    for (var i = 0; i < count; i++) {
      final var file =
          (MemorySegment)
              handle("g_list_model_get_item", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT))
                  .invokeExact(model, i);
      result.add(path(file));
      GLib.gObjectUnref(file);
    }
    return result;
  }

  private static Path path(MemorySegment file) throws Throwable {
    final var raw =
        (MemorySegment) handle("g_file_get_path", FunctionDescriptor.of(ADDRESS, ADDRESS)).invokeExact(file);
    try {
      return Path.of(raw.reinterpret(Long.MAX_VALUE).getString(0));
    } finally {
      GLib.gFree(raw);
    }
  }
}
