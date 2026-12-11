package io.avaje.webview.windows;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import io.avaje.webview.FileFilter;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The dialogs of the Windows shell that Explorer shows ({@code IFileOpenDialog} and {@code
 * IFileSaveDialog}), with the address bar, the navigation pane, search and the folder picker. They
 * are modal and return when the user is done.
 */
final class WinShellDialog {

  private static final Linker LINKER = Linker.nativeLinker();
  private static final SymbolLookup OLE32 = SymbolLookup.libraryLookup("ole32", Arena.global());
  private static final SymbolLookup SHELL32 = SymbolLookup.libraryLookup("shell32", Arena.global());

  /** {@code HRESULT CoCreateInstance(REFCLSID, LPUNKNOWN, DWORD, REFIID, LPVOID*)} */
  private static final MethodHandle CO_CREATE_INSTANCE =
      LINKER.downcallHandle(
          OLE32.find("CoCreateInstance").orElseThrow(),
          FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS));

  /** {@code HRESULT CoInitializeEx(LPVOID, DWORD)} */
  private static final MethodHandle CO_INITIALIZE =
      LINKER.downcallHandle(
          OLE32.find("CoInitializeEx").orElseThrow(), FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));

  /** {@code void CoUninitialize()} */
  private static final MethodHandle CO_UNINITIALIZE =
      LINKER.downcallHandle(OLE32.find("CoUninitialize").orElseThrow(), FunctionDescriptor.ofVoid());

  /** {@code HRESULT SHCreateItemFromParsingName(PCWSTR, IBindCtx*, REFIID, void**)} */
  private static final MethodHandle ITEM_FROM_PATH =
      LINKER.downcallHandle(
          SHELL32.find("SHCreateItemFromParsingName").orElseThrow(),
          FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, ADDRESS));

  private static final String CLSID_FILE_OPEN_DIALOG = "DC1C5A9C-E88A-4DDE-A5A1-60F82A20AEF7";
  private static final String CLSID_FILE_SAVE_DIALOG = "C0B4E2F3-BA21-4773-8DBA-335EC946EB8B";
  private static final String IID_FILE_OPEN_DIALOG = "D57C7288-D4AD-4768-BE02-9D969532D960";
  private static final String IID_FILE_SAVE_DIALOG = "84BCCD23-5FDE-4CDB-AEA4-AF64B83D78AB";
  private static final String IID_SHELL_ITEM = "43826D1E-E718-42EE-BC55-A1E261C37BFE";

  // FILEOPENDIALOGOPTIONS
  private static final int FOS_OVERWRITEPROMPT = 0x2;
  private static final int FOS_NOCHANGEDIR = 0x8;
  private static final int FOS_PICKFOLDERS = 0x20;
  private static final int FOS_FORCEFILESYSTEM = 0x40;
  private static final int FOS_ALLOWMULTISELECT = 0x200;
  private static final int FOS_PATHMUSTEXIST = 0x800;
  private static final int FOS_FILEMUSTEXIST = 0x1000;

  private static final int SIGDN_FILESYSPATH = 0x80058000;
  private static final int CLSCTX_INPROC_SERVER = 0x1;
  private static final int COINIT_APARTMENTTHREADED = 0x2;
  private static final int COINIT_DISABLE_OLE1DDE = 0x4;

  /** {@code HRESULT_FROM_WIN32(ERROR_CANCELLED)}, what Show returns when the user cancels. */
  private static final int CANCELLED = 0x800704C7;

  /** What the dialog asks for. */
  enum Kind {
    OPEN,
    OPEN_MANY,
    SAVE,
    FOLDER
  }

  private WinShellDialog() {}

  /**
   * Shows the dialog.
   *
   * @param owner the window the dialog belongs to
   * @param kind what to ask for
   * @param title the title, or {@code null}
   * @param directory the folder to start in, or {@code null}
   * @param suggestedName the file name to start with, or {@code null}
   * @param filters the file types, may be empty
   * @return the chosen paths, empty if cancelled, {@code null} if the shell dialog can't be created
   *     and the caller should use the old dialogs
   */
  static @Nullable List<Path> show(
      MemorySegment owner,
      Kind kind,
      @Nullable String title,
      @Nullable Path directory,
      @Nullable String suggestedName,
      List<FileFilter> filters) {
    final var save = kind == Kind.SAVE;
    try (var a = Arena.ofConfined()) {
      final var init =
          (int)
              CO_INITIALIZE.invokeExact(
                  MemorySegment.NULL, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
      try {
        final var out = a.allocate(ADDRESS);
        final var created =
            (int)
                CO_CREATE_INSTANCE.invokeExact(
                    Win32.guid(a, save ? CLSID_FILE_SAVE_DIALOG : CLSID_FILE_OPEN_DIALOG),
                    MemorySegment.NULL,
                    CLSCTX_INPROC_SERVER,
                    Win32.guid(a, save ? IID_FILE_SAVE_DIALOG : IID_FILE_OPEN_DIALOG),
                    out);
        if (created < 0 || out.get(ADDRESS, 0).address() == 0) {
          return null;
        }
        final var dialog = out.get(ADDRESS, 0);
        try {
          return run(a, dialog, owner, kind, title, directory, suggestedName, filters);
        } finally {
          Win32.release(dialog);
        }
      } finally {
        if (init >= 0) {
          CO_UNINITIALIZE.invokeExact();
        }
      }
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  private static List<Path> run(
      Arena a,
      MemorySegment dialog,
      MemorySegment owner,
      Kind kind,
      @Nullable String title,
      @Nullable Path directory,
      @Nullable String suggestedName,
      List<FileFilter> filters)
      throws Throwable {
    final var options = a.allocate(JAVA_INT);
    final var getOptions =
        Win32.resolve(dialog, 10, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    final var _ = (int) getOptions.invokeExact(dialog, options);
    var flags = options.get(JAVA_INT, 0) | FOS_FORCEFILESYSTEM | FOS_NOCHANGEDIR | FOS_PATHMUSTEXIST;
    switch (kind) {
      case FOLDER -> flags |= FOS_PICKFOLDERS;
      case SAVE -> flags |= FOS_OVERWRITEPROMPT;
      case OPEN_MANY -> flags |= FOS_ALLOWMULTISELECT | FOS_FILEMUSTEXIST;
      case OPEN -> flags |= FOS_FILEMUSTEXIST;
    }
    final var setOptions = Win32.resolve(dialog, 9, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
    final var _ = (int) setOptions.invokeExact(dialog, flags);

    if (title != null) {
      final var setTitle = Win32.resolve(dialog, 17, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      final var _ = (int) setTitle.invokeExact(dialog, wide(a, title));
    }
    if (kind != Kind.FOLDER && !filters.isEmpty()) {
      setFilters(a, dialog, filters, kind == Kind.SAVE);
    }
    if (kind == Kind.SAVE && suggestedName != null) {
      final var setName = Win32.resolve(dialog, 15, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      final var _ = (int) setName.invokeExact(dialog, wide(a, suggestedName));
    }
    if (directory != null) {
      setFolder(a, dialog, directory);
    }

    final var show = Win32.resolve(dialog, 3, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    final var hr = (int) show.invokeExact(dialog, owner);
    if (hr == CANCELLED) {
      return List.of();
    }
    if (hr < 0) {
      throw new IllegalStateException("IFileDialog::Show failed: 0x" + Integer.toHexString(hr));
    }
    return results(a, dialog, kind);
  }

  /** Sets the file types; the list shows "Name (*.ext)" like the old dialogs did. */
  private static void setFilters(
      Arena a, MemorySegment dialog, List<FileFilter> filters, boolean save) throws Throwable {
    final var specs = a.allocate(16L * filters.size(), 8);
    for (var i = 0; i < filters.size(); i++) {
      final var filter = filters.get(i);
      final var pattern = new StringBuilder();
      for (final var ext : filter.extensions()) {
        if (!pattern.isEmpty()) {
          pattern.append(';');
        }
        pattern.append("*.").append(ext);
      }
      if (pattern.isEmpty()) {
        pattern.append("*.*");
      }
      specs.set(ADDRESS, 16L * i, wide(a, filter.name() + " (" + pattern + ")"));
      specs.set(ADDRESS, 16L * i + 8, wide(a, pattern.toString()));
    }
    final var setTypes =
        Win32.resolve(dialog, 4, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS));
    final var _ = (int) setTypes.invokeExact(dialog, filters.size(), specs);
    final var setIndex = Win32.resolve(dialog, 5, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));
    final var _ = (int) setIndex.invokeExact(dialog, 1);
    if (save && !filters.getFirst().extensions().isEmpty()) {
      // the ending to add when the user types none
      final var setExtension =
          Win32.resolve(dialog, 22, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      final var _ =
          (int) setExtension.invokeExact(dialog, wide(a, filters.getFirst().extensions().getFirst()));
    }
  }

  /** Starts the dialog in {@code directory}. */
  private static void setFolder(Arena a, MemorySegment dialog, Path directory) throws Throwable {
    final var item = a.allocate(ADDRESS);
    final var created =
        (int)
            ITEM_FROM_PATH.invokeExact(
                wide(a, directory.toAbsolutePath().toString()),
                MemorySegment.NULL,
                Win32.guid(a, IID_SHELL_ITEM),
                item);
    if (created < 0 || item.get(ADDRESS, 0).address() == 0) {
      return;
    }
    final var shellItem = item.get(ADDRESS, 0);
    try {
      final var setFolder =
          Win32.resolve(dialog, 12, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      final var _ = (int) setFolder.invokeExact(dialog, shellItem);
    } finally {
      Win32.release(shellItem);
    }
  }

  private static List<Path> results(Arena a, MemorySegment dialog, Kind kind) throws Throwable {
    final var paths = new ArrayList<Path>();
    final var out = a.allocate(ADDRESS);
    if (kind == Kind.OPEN_MANY) {
      final var getResults =
          Win32.resolve(dialog, 27, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
      if ((int) getResults.invokeExact(dialog, out) < 0) {
        return paths;
      }
      final var array = out.get(ADDRESS, 0);
      try {
        final var count = a.allocate(JAVA_INT);
        final var getCount =
            Win32.resolve(array, 7, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
        final var _ = (int) getCount.invokeExact(array, count);
        final var getItem =
            Win32.resolve(array, 8, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS));
        for (var i = 0; i < count.get(JAVA_INT, 0); i++) {
          final var item = a.allocate(ADDRESS);
          if ((int) getItem.invokeExact(array, i, item) >= 0) {
            addPath(a, item.get(ADDRESS, 0), paths);
          }
        }
      } finally {
        Win32.release(array);
      }
      return paths;
    }
    final var getResult = Win32.resolve(dialog, 20, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));
    if ((int) getResult.invokeExact(dialog, out) >= 0) {
      addPath(a, out.get(ADDRESS, 0), paths);
    }
    return paths;
  }

  /** Reads the file system path of {@code item} into {@code paths} and releases the item. */
  private static void addPath(Arena a, MemorySegment item, List<Path> paths) throws Throwable {
    if (item.address() == 0) {
      return;
    }
    try {
      final var name = a.allocate(ADDRESS);
      final var getName =
          Win32.resolve(item, 5, FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS));
      if ((int) getName.invokeExact(item, SIGDN_FILESYSPATH, name) < 0) {
        return;
      }
      final var text = name.get(ADDRESS, 0);
      if (text.address() == 0) {
        return;
      }
      try {
        paths.add(Path.of(read(text)));
      } finally {
        Win32.CoTaskMemFree.invokeExact(text);
      }
    } finally {
      Win32.release(item);
    }
  }

  private static String read(MemorySegment pointer) {
    final var text = pointer.reinterpret(2L * 32768);
    var end = 0L;
    while (end + 2 <= text.byteSize() && text.get(JAVA_SHORT, end) != 0) {
      end += 2;
    }
    final var bytes = new byte[(int) end];
    MemorySegment.copy(text, 0, MemorySegment.ofArray(bytes), 0, bytes.length);
    return new String(bytes, StandardCharsets.UTF_16LE);
  }

  private static MemorySegment wide(Arena a, String value) {
    return a.allocateFrom(value, StandardCharsets.UTF_16LE);
  }
}
