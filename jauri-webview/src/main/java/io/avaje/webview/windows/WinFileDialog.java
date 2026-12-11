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
 * The file dialogs of Windows: {@code GetOpenFileNameW} and {@code GetSaveFileNameW} for files,
 * {@code SHBrowseForFolderW} for folders. They are modal, run on the UI thread and return when the
 * user is done.
 */
final class WinFileDialog {

  private static final Linker LINKER = Linker.nativeLinker();
  private static final SymbolLookup COMDLG32 =
      SymbolLookup.libraryLookup("comdlg32", Arena.global());
  private static final SymbolLookup SHELL32 = SymbolLookup.libraryLookup("shell32", Arena.global());

  /** {@code BOOL GetOpenFileNameW(OPENFILENAMEW*)} */
  private static final MethodHandle GET_OPEN =
      LINKER.downcallHandle(
          COMDLG32.find("GetOpenFileNameW").orElseThrow(),
          FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /** {@code BOOL GetSaveFileNameW(OPENFILENAMEW*)} */
  private static final MethodHandle GET_SAVE =
      LINKER.downcallHandle(
          COMDLG32.find("GetSaveFileNameW").orElseThrow(),
          FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /** {@code PIDLIST_ABSOLUTE SHBrowseForFolderW(BROWSEINFOW*)} */
  private static final MethodHandle BROWSE_FOLDER =
      LINKER.downcallHandle(
          SHELL32.find("SHBrowseForFolderW").orElseThrow(),
          FunctionDescriptor.of(ADDRESS, ADDRESS));

  /** {@code BOOL SHGetPathFromIDListW(PCIDLIST_ABSOLUTE, LPWSTR)} */
  private static final MethodHandle PATH_FROM_ID_LIST =
      LINKER.downcallHandle(
          SHELL32.find("SHGetPathFromIDListW").orElseThrow(),
          FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

  // OPENFILENAMEW flags
  private static final int OFN_OVERWRITEPROMPT = 0x00000002;
  private static final int OFN_NOCHANGEDIR = 0x00000008;
  private static final int OFN_ALLOWMULTISELECT = 0x00000200;
  private static final int OFN_PATHMUSTEXIST = 0x00000800;
  private static final int OFN_FILEMUSTEXIST = 0x00001000;
  private static final int OFN_EXPLORER = 0x00080000;
  // BROWSEINFOW flags
  private static final int BIF_RETURNONLYFSDIRS = 0x00000001;
  private static final int BIF_NEWDIALOGSTYLE = 0x00000040;

  /** Characters of the buffer that takes the chosen path or paths. */
  private static final int BUFFER_CHARS = 65536;

  /** {@code sizeof(OPENFILENAMEW)} on 64 bit Windows. */
  private static final int OFN_SIZE = 152;

  private WinFileDialog() {}

  /** {@code BFFM_INITIALIZED}, the message that says the folder dialog is open. */
  private static final int BFFM_INITIALIZED = 1;

  /** {@code BFFM_SETSELECTIONW}. */
  private static final int BFFM_SETSELECTIONW = 0x467;

  /** The callback of the folder dialog, it lives as long as the class. */
  private static final MemorySegment BROWSE_CALLBACK = browseCallback();

  private static MemorySegment browseCallback() {
    try {
      final var target =
          java.lang.invoke.MethodHandles.lookup()
              .findStatic(
                  WinFileDialog.class,
                  "onBrowse",
                  java.lang.invoke.MethodType.methodType(
                      int.class, MemorySegment.class, int.class, long.class, long.class));
      return LINKER.upcallStub(
          target,
          FunctionDescriptor.of(
              JAVA_INT, ADDRESS, JAVA_INT, java.lang.foreign.ValueLayout.JAVA_LONG, java.lang.foreign.ValueLayout.JAVA_LONG),
          Arena.global());
    } catch (final ReflectiveOperationException e) {
      throw new ExceptionInInitializerError(e);
    }
  }

  /** {@code BrowseCallbackProc}: selects the start folder, {@code data} points at its path. */
  @SuppressWarnings("unused")
  private static int onBrowse(MemorySegment hwnd, int message, long param, long data) {
    if (message == BFFM_INITIALIZED && data != 0) {
      try {
        final var _ =
            (long)
                Win32.SendMessageW.invokeExact(
                    hwnd, BFFM_SETSELECTIONW, 1L, MemorySegment.ofAddress(data));
      } catch (final Throwable ignored) {
      }
    }
    return 0;
  }

  /**
   * Shows a dialog for files.
   *
   * @param owner the window the dialog belongs to
   * @param save {@code true} for a save dialog
   * @param many {@code true} to let the user select several files
   * @param title the title, or {@code null}
   * @param directory the folder to start in, or {@code null}
   * @param suggestedName the file name to start with, or {@code null}
   * @param filters the file types, may be empty
   * @return the chosen files, empty if cancelled
   */
  static List<Path> files(
      MemorySegment owner,
      boolean save,
      boolean many,
      @Nullable String title,
      @Nullable Path directory,
      @Nullable String suggestedName,
      List<FileFilter> filters) {
    final var kind =
        save ? WinShellDialog.Kind.SAVE : many ? WinShellDialog.Kind.OPEN_MANY : WinShellDialog.Kind.OPEN;
    final var chosen = WinShellDialog.show(owner, kind, title, directory, suggestedName, filters);
    if (chosen != null) {
      return chosen;
    }
    return oldFiles(owner, save, many, title, directory, suggestedName, filters);
  }

  /** The dialog of the common dialog library, for a system where the shell dialog can't be made. */
  private static List<Path> oldFiles(
      MemorySegment owner,
      boolean save,
      boolean many,
      @Nullable String title,
      @Nullable Path directory,
      @Nullable String suggestedName,
      List<FileFilter> filters) {
    try (var a = Arena.ofConfined()) {
      final var ofn = a.allocate(OFN_SIZE, 8);
      final var buffer = a.allocate(2L * BUFFER_CHARS, 2);
      if (suggestedName != null) {
        final var name = suggestedName.getBytes(StandardCharsets.UTF_16LE);
        final var n = (int) Math.min(name.length, 2L * (BUFFER_CHARS - 2));
        MemorySegment.copy(MemorySegment.ofArray(name), 0, buffer, 0, n);
      }
      ofn.set(JAVA_INT, 0, OFN_SIZE);
      ofn.set(ADDRESS, 8, owner);
      final var filterText = filterText(filters);
      if (filterText != null) {
        ofn.set(ADDRESS, 24, a.allocate(filterText.length, 2).copyFrom(MemorySegment.ofArray(filterText)));
        ofn.set(JAVA_INT, 44, 1); // nFilterIndex, one based
      }
      ofn.set(ADDRESS, 48, buffer);
      ofn.set(JAVA_INT, 56, BUFFER_CHARS);
      if (title != null) {
        ofn.set(ADDRESS, 88, a.allocateFrom(title, StandardCharsets.UTF_16LE));
      }
      if (directory != null) {
        // lpstrInitialDir
        ofn.set(
            ADDRESS,
            80,
            a.allocateFrom(directory.toAbsolutePath().toString(), StandardCharsets.UTF_16LE));
      }
      var flags = OFN_EXPLORER | OFN_NOCHANGEDIR | OFN_PATHMUSTEXIST;
      if (save) {
        flags |= OFN_OVERWRITEPROMPT;
        if (!filters.isEmpty() && !filters.getFirst().extensions().isEmpty()) {
          // lpstrDefExt: the ending to add when the user types none
          ofn.set(
              ADDRESS,
              104,
              a.allocateFrom(filters.getFirst().extensions().getFirst(), StandardCharsets.UTF_16LE));
        }
      } else {
        flags |= OFN_FILEMUSTEXIST;
        if (many) {
          flags |= OFN_ALLOWMULTISELECT;
        }
      }
      ofn.set(JAVA_INT, 96, flags);
      final var ok = (int) (save ? GET_SAVE : GET_OPEN).invokeExact(ofn);
      if (ok == 0) {
        return List.of(); // cancelled, or the user picked nothing
      }
      return paths(buffer);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Shows the dialog for a folder.
   *
   * @param owner the window the dialog belongs to
   * @param title the text above the tree, or {@code null}
   * @param directory the folder that is selected at first, or {@code null}
   * @return the folder, empty if cancelled
   */
  static List<Path> folder(
      MemorySegment owner, @Nullable String title, @Nullable Path directory) {
    final var chosen =
        WinShellDialog.show(owner, WinShellDialog.Kind.FOLDER, title, directory, null, List.of());
    if (chosen != null) {
      return chosen;
    }
    return oldFolder(owner, title, directory);
  }

  /** The tree dialog of the shell, for a system where the shell dialog can't be made. */
  private static List<Path> oldFolder(
      MemorySegment owner, @Nullable String title, @Nullable Path directory) {
    try (var a = Arena.ofConfined()) {
      final var info = a.allocate(64, 8);
      final var display = a.allocate(2L * 260, 2);
      info.set(ADDRESS, 0, owner);
      info.set(ADDRESS, 16, display);
      if (title != null) {
        info.set(ADDRESS, 24, a.allocateFrom(title, StandardCharsets.UTF_16LE));
      }
      info.set(JAVA_INT, 32, BIF_RETURNONLYFSDIRS | BIF_NEWDIALOGSTYLE);
      if (directory != null) {
        // lpfn and lParam: the callback selects the folder as soon as the dialog is there
        info.set(ADDRESS, 40, BROWSE_CALLBACK);
        info.set(
            ADDRESS,
            48,
            a.allocateFrom(directory.toAbsolutePath().toString(), StandardCharsets.UTF_16LE));
      }
      final var idList = (MemorySegment) BROWSE_FOLDER.invokeExact(info);
      if (idList.address() == 0) {
        return List.of();
      }
      try {
        final var path = a.allocate(2L * 32768, 2);
        final var ok = (int) PATH_FROM_ID_LIST.invokeExact(idList, path);
        if (ok == 0) {
          return List.of(); // a virtual folder, like "This PC", has no path
        }
        return List.of(Path.of(wide(path, 0)));
      } finally {
        Win32.CoTaskMemFree.invokeExact(idList);
      }
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * The filter string of the dialog: pairs of a text and a pattern, each ended by a zero, the
   * whole list by another zero.
   */
  private static byte @Nullable [] filterText(List<FileFilter> filters) {
    if (filters.isEmpty()) {
      return null;
    }
    final var text = new StringBuilder();
    for (final var filter : filters) {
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
      text.append(filter.name()).append(" (").append(pattern).append(")\0").append(pattern).append('\0');
    }
    text.append('\0');
    return text.toString().getBytes(StandardCharsets.UTF_16LE);
  }

  /**
   * Reads the buffer: one path, or with several files the folder first and then the file names,
   * all separated by zeros and ended by two.
   */
  private static List<Path> paths(MemorySegment buffer) {
    final var first = wide(buffer, 0);
    final var next = 2L * (first.length() + 1);
    if (buffer.get(JAVA_SHORT, next) == 0) {
      return List.of(Path.of(first)); // a single path
    }
    final var folder = Path.of(first);
    final var result = new ArrayList<Path>();
    var offset = next;
    while (offset < buffer.byteSize() - 2 && buffer.get(JAVA_SHORT, offset) != 0) {
      final var name = wide(buffer, offset);
      result.add(folder.resolve(name));
      offset += 2L * (name.length() + 1);
    }
    return result;
  }

  /** The zero ended UTF-16 string at {@code offset}. */
  private static String wide(MemorySegment segment, long offset) {
    var end = offset;
    while (end + 2 <= segment.byteSize() && segment.get(JAVA_SHORT, end) != 0) {
      end += 2;
    }
    final var bytes = new byte[(int) (end - offset)];
    MemorySegment.copy(segment, offset, MemorySegment.ofArray(bytes), 0, bytes.length);
    return new String(bytes, StandardCharsets.UTF_16LE);
  }
}
