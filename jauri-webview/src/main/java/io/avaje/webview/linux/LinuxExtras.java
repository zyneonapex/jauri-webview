package io.avaje.webview.linux;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

/**
 * WebKitGTK 6.0 calls beyond the basic view: web views with their own {@code
 * WebKitNetworkSession} (a data folder per app instead of the shared default) and the Web
 * Inspector.
 *
 * <p>Everything here runs on the GTK thread.
 */
final class LinuxExtras {

  /** The native linker that creates the downcall handles and upcall stubs. */
  private static final Linker LINKER = Linker.nativeLinker();

  /** Symbol lookup of the native library {@code lookup}. */
  private static final SymbolLookup LOOKUP =
      SymbolLookup.libraryLookup("libwebkitgtk-6.0.so.4", Arena.global())
          .or(SymbolLookup.libraryLookup("libgobject-2.0.so.0", Arena.global()));

  /** {@code webkit_network_session_new(const char* data_dir, const char* cache_dir)} */
  private static final MethodHandle NETWORK_SESSION_NEW =
      downcall("webkit_network_session_new", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));

  /** {@code webkit_web_view_get_type() -> GType} */
  private static final MethodHandle WEB_VIEW_GET_TYPE =
      downcall("webkit_web_view_get_type", FunctionDescriptor.of(JAVA_LONG));

  /** {@code g_object_new(GType, "network-session", session, NULL)}, variadic after the name. */
  private static final MethodHandle G_OBJECT_NEW_WITH_SESSION =
      LINKER.downcallHandle(
          LOOKUP.find("g_object_new").orElseThrow(),
          FunctionDescriptor.of(ADDRESS, JAVA_LONG, ADDRESS, ADDRESS, ADDRESS),
          Linker.Option.firstVariadicArg(2));

  /** {@code webkit_web_view_get_inspector(WebKitWebView*) -> WebKitWebInspector*} */
  private static final MethodHandle GET_INSPECTOR =
      downcall("webkit_web_view_get_inspector", FunctionDescriptor.of(ADDRESS, ADDRESS));

  /** {@code webkit_web_inspector_show(WebKitWebInspector*)} */
  private static final MethodHandle INSPECTOR_SHOW =
      downcall("webkit_web_inspector_show", FunctionDescriptor.ofVoid(ADDRESS));

  /** One network session per data folder, shared by every view using that folder. */
  private static final Map<Path, MemorySegment> sessions = new HashMap<>();

  /** Not instantiable. */
  private LinuxExtras() {}

  /**
   * Creates a web view whose browser data lives in the given folder: data directly in it, caches
   * in its {@code cache} subfolder.
   *
   * @param dataDirectory the folder
   * @return a {@code WebKitWebView*} with a floating reference, like {@code webkit_web_view_new()}
   */
  static synchronized MemorySegment webViewWithDataDirectory(Path dataDirectory) {
    try (var a = Arena.ofConfined()) {
      var session = sessions.get(dataDirectory);
      if (session == null) {
        final var cache = dataDirectory.resolve("cache");
        Files.createDirectories(cache);
        session =
            (MemorySegment)
                NETWORK_SESSION_NEW.invokeExact(
                    a.allocateFrom(dataDirectory.toString()), a.allocateFrom(cache.toString()));
        // Kept for the lifetime of the process, every later view of the folder reuses it.
        sessions.put(dataDirectory, session);
      }
      final var type = (long) WEB_VIEW_GET_TYPE.invokeExact();
      return (MemorySegment)
          G_OBJECT_NEW_WITH_SESSION.invokeExact(
              type, a.allocateFrom("network-session"), session, MemorySegment.NULL);
    } catch (final Throwable t) {
      throw new RuntimeException("Failed to create a web view for " + dataDirectory, t);
    }
  }

  /**
   * Shows the Web Inspector of a view in its own window.
   *
   * @param webView the {@code WebKitWebView*}
   */
  static void showInspector(MemorySegment webView) {
    try {
      final var inspector = (MemorySegment) GET_INSPECTOR.invokeExact(webView);
      if (inspector.address() != 0) {
        INSPECTOR_SHOW.invokeExact(inspector);
      }
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /** Looks up a native symbol and binds it to a downcall handle. */
  private static MethodHandle downcall(String symbol, FunctionDescriptor descriptor) {
    return LINKER.downcallHandle(
        LOOKUP
            .find(symbol)
            .orElseThrow(() -> new UnsatisfiedLinkError("Symbol not found: " + symbol)),
        descriptor);
  }
}
