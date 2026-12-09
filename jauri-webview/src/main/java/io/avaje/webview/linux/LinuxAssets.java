package io.avaje.webview.linux;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import io.avaje.webview.WebviewAsset;
import io.avaje.webview.WebviewAssetHandler;
import io.avaje.webview.WebviewAssetRequest;

/**
 * App schemes for WebKitGTK 6.0: {@code webkit_web_context_register_uri_scheme} with one shared
 * upcall that routes each {@code WebKitURISchemeRequest} to the handler of its web view.
 *
 * <p>A scheme can only be registered once per {@code WebKitWebContext}, and every view created
 * with {@code webkit_web_view_new()} shares the default context, so the registration is global
 * and the handlers are looked up by view. The scheme is marked secure (pages are a secure
 * context) and CORS-enabled. Responses carry their HTTP headers through a {@code
 * SoupMessageHeaders}, so a Content-Security-Policy header applies like over HTTP.
 *
 * <p>Everything here runs on the GTK thread.
 */
final class LinuxAssets {

  /** The logger of the library. */
  private static final System.Logger log = System.getLogger("io.avaje.webview");

  /** Constant {@code SOUP_MESSAGE_HEADERS_RESPONSE}. */
  private static final int SOUP_MESSAGE_HEADERS_RESPONSE = 1;

  /** The native linker that creates the downcall handles and upcall stubs. */
  private static final Linker LINKER = Linker.nativeLinker();

  /** Symbol lookup of the native library {@code lookup}. */
  private static final SymbolLookup LOOKUP =
      SymbolLookup.libraryLookup("libwebkitgtk-6.0.so.4", Arena.global())
          .or(SymbolLookup.libraryLookup("libsoup-3.0.so.0", Arena.global()))
          .or(SymbolLookup.libraryLookup("libgio-2.0.so.0", Arena.global()))
          .or(SymbolLookup.libraryLookup("libglib-2.0.so.0", Arena.global()))
          .or(SymbolLookup.libraryLookup("libgobject-2.0.so.0", Arena.global()));

  /** Downcall handle: get context. */
  private static final MethodHandle GET_CONTEXT =
      downcall("webkit_web_view_get_context", FunctionDescriptor.of(ADDRESS, ADDRESS));
  /** Downcall handle: register uri scheme. */
  private static final MethodHandle REGISTER_URI_SCHEME =
      downcall(
          "webkit_web_context_register_uri_scheme",
          FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS));
  /** Downcall handle: get security manager. */
  private static final MethodHandle GET_SECURITY_MANAGER =
      downcall("webkit_web_context_get_security_manager", FunctionDescriptor.of(ADDRESS, ADDRESS));
  /** Downcall handle: register as secure. */
  private static final MethodHandle REGISTER_AS_SECURE =
      downcall(
          "webkit_security_manager_register_uri_scheme_as_secure",
          FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));
  /** Downcall handle: register as cors enabled. */
  private static final MethodHandle REGISTER_AS_CORS_ENABLED =
      downcall(
          "webkit_security_manager_register_uri_scheme_as_cors_enabled",
          FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));
  /** Downcall handle: request get web view. */
  private static final MethodHandle REQUEST_GET_WEB_VIEW =
      downcall("webkit_uri_scheme_request_get_web_view", FunctionDescriptor.of(ADDRESS, ADDRESS));
  /** Downcall handle: request get scheme. */
  private static final MethodHandle REQUEST_GET_SCHEME =
      downcall("webkit_uri_scheme_request_get_scheme", FunctionDescriptor.of(ADDRESS, ADDRESS));
  /** Downcall handle: request get uri. */
  private static final MethodHandle REQUEST_GET_URI =
      downcall("webkit_uri_scheme_request_get_uri", FunctionDescriptor.of(ADDRESS, ADDRESS));
  /** Downcall handle: request get path. */
  private static final MethodHandle REQUEST_GET_PATH =
      downcall("webkit_uri_scheme_request_get_path", FunctionDescriptor.of(ADDRESS, ADDRESS));
  /** Downcall handle: request get http method. */
  private static final MethodHandle REQUEST_GET_HTTP_METHOD =
      downcall(
          "webkit_uri_scheme_request_get_http_method", FunctionDescriptor.of(ADDRESS, ADDRESS));
  /** Downcall handle: request finish with response. */
  private static final MethodHandle REQUEST_FINISH_WITH_RESPONSE =
      downcall(
          "webkit_uri_scheme_request_finish_with_response",
          FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));
  /** Downcall handle: response new. */
  private static final MethodHandle RESPONSE_NEW =
      downcall(
          "webkit_uri_scheme_response_new", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_LONG));
  /** Downcall handle: response set status. */
  private static final MethodHandle RESPONSE_SET_STATUS =
      downcall(
          "webkit_uri_scheme_response_set_status",
          FunctionDescriptor.ofVoid(ADDRESS, JAVA_INT, ADDRESS));
  /** Downcall handle: response set content type. */
  private static final MethodHandle RESPONSE_SET_CONTENT_TYPE =
      downcall(
          "webkit_uri_scheme_response_set_content_type",
          FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));
  /** Downcall handle: response set http headers. */
  private static final MethodHandle RESPONSE_SET_HTTP_HEADERS =
      downcall(
          "webkit_uri_scheme_response_set_http_headers",
          FunctionDescriptor.ofVoid(ADDRESS, ADDRESS));
  /** Downcall handle: soup headers new. */
  private static final MethodHandle SOUP_HEADERS_NEW =
      downcall("soup_message_headers_new", FunctionDescriptor.of(ADDRESS, JAVA_INT));
  /** Downcall handle: soup headers append. */
  private static final MethodHandle SOUP_HEADERS_APPEND =
      downcall(
          "soup_message_headers_append", FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS));
  /** Downcall handle: g bytes new. */
  private static final MethodHandle G_BYTES_NEW =
      downcall("g_bytes_new", FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_LONG));
  /** Downcall handle: g bytes unref. */
  private static final MethodHandle G_BYTES_UNREF =
      downcall("g_bytes_unref", FunctionDescriptor.ofVoid(ADDRESS));
  /** Downcall handle: g memory input stream new from bytes. */
  private static final MethodHandle G_MEMORY_INPUT_STREAM_NEW_FROM_BYTES =
      downcall(
          "g_memory_input_stream_new_from_bytes", FunctionDescriptor.of(ADDRESS, ADDRESS));
  /** Downcall handle: g object unref. */
  private static final MethodHandle G_OBJECT_UNREF =
      downcall("g_object_unref", FunctionDescriptor.ofVoid(ADDRESS));

  /** Handlers by web view address, then by scheme. */
  private static final Map<Long, Map<String, WebviewAssetHandler>> handlers =
      new ConcurrentHashMap<>();

  /** Registered context and scheme pairs, as {@code address:scheme}. */
  private static final Set<String> registered = new HashSet<>();

  /** The shared {@code WebKitURISchemeRequestCallback}, created on first use. */
  private static MemorySegment callback;

  /** Not instantiable. */
  private LinuxAssets() {}

  /**
   * Registers the scheme on the view's context (once) and the handler for the view.
   *
   * @param webView the {@code WebKitWebView*}
   * @param scheme the validated scheme
   * @param handler the handler
   */
  static synchronized void register(
      MemorySegment webView, String scheme, WebviewAssetHandler handler) {
    handlers.computeIfAbsent(webView.address(), _ -> new ConcurrentHashMap<>()).put(scheme, handler);
    try (var a = Arena.ofConfined()) {
      final var context = (MemorySegment) GET_CONTEXT.invokeExact(webView);
      if (!registered.add(context.address() + ":" + scheme)) {
        return;
      }
      final var name = a.allocateFrom(scheme);
      REGISTER_URI_SCHEME.invokeExact(
          context, name, callback(), MemorySegment.NULL, MemorySegment.NULL);
      final var security = (MemorySegment) GET_SECURITY_MANAGER.invokeExact(context);
      REGISTER_AS_SECURE.invokeExact(security, name);
      REGISTER_AS_CORS_ENABLED.invokeExact(security, name);
    } catch (final Throwable t) {
      throw new RuntimeException("Failed to register app scheme " + scheme, t);
    }
  }

  /**
   * Forgets the handlers of a closed view.
   *
   * @param webView the {@code WebKitWebView*}
   */
  static void unregister(MemorySegment webView) {
    if (webView != null) {
      handlers.remove(webView.address());
    }
  }

  /** Creates the upcall stub for the scheme request callback. */
  private static MemorySegment callback() throws ReflectiveOperationException {
    if (callback == null) {
      final var handle =
          MethodHandles.lookup()
              .findStatic(
                  LinuxAssets.class,
                  "onRequest",
                  MethodType.methodType(void.class, MemorySegment.class, MemorySegment.class));
      callback =
          LINKER.upcallStub(handle, FunctionDescriptor.ofVoid(ADDRESS, ADDRESS), Arena.global());
    }
    return callback;
  }

  /** {@code WebKitURISchemeRequestCallback}: answers one request synchronously. */
  @SuppressWarnings("unused")
  private static void onRequest(MemorySegment request, MemorySegment ignoredData) {
    WebviewAsset asset;
    try {
      final var view = (MemorySegment) REQUEST_GET_WEB_VIEW.invokeExact(request);
      final var scheme = string((MemorySegment) REQUEST_GET_SCHEME.invokeExact(request));
      final var uri = string((MemorySegment) REQUEST_GET_URI.invokeExact(request));
      final var path = string((MemorySegment) REQUEST_GET_PATH.invokeExact(request));
      final var method = string((MemorySegment) REQUEST_GET_HTTP_METHOD.invokeExact(request));
      final var byScheme = handlers.get(view.address());
      final var handler = byScheme == null ? null : byScheme.get(scheme);
      if (handler == null) {
        asset = WebviewAsset.status(404);
      } else {
        asset =
            handler.handle(
                new WebviewAssetRequest(
                    method.isEmpty() ? "GET" : method, uri, path.isEmpty() ? "/" : path));
        if (asset == null) {
          asset = WebviewAsset.status(404);
        }
      }
    } catch (final Throwable t) {
      log.log(System.Logger.Level.ERROR, "App scheme request failed", t);
      asset = WebviewAsset.status(500);
    }
    try {
      finish(request, asset);
    } catch (final Throwable t) {
      log.log(System.Logger.Level.ERROR, "Failed to answer app scheme request", t);
    }
  }

  /** Answers a request with the asset, or with {@code 404} for {@code null}. */
  private static void finish(MemorySegment request, WebviewAsset asset) throws Throwable {
    try (var a = Arena.ofConfined()) {
      final var body = asset.body();
      final var data = a.allocate(Math.max(body.length, 1));
      MemorySegment.copy(body, 0, data, java.lang.foreign.ValueLayout.JAVA_BYTE, 0, body.length);
      // g_bytes_new copies, so the confined arena can go away after this call.
      final var bytes = (MemorySegment) G_BYTES_NEW.invokeExact(data, (long) body.length);
      final var stream = (MemorySegment) G_MEMORY_INPUT_STREAM_NEW_FROM_BYTES.invokeExact(bytes);
      G_BYTES_UNREF.invokeExact(bytes);
      final var response = (MemorySegment) RESPONSE_NEW.invokeExact(stream, (long) body.length);
      G_OBJECT_UNREF.invokeExact(stream);
      RESPONSE_SET_STATUS.invokeExact(response, asset.status(), MemorySegment.NULL);
      // WebKit wants the bare MIME type here; parameters such as the charset go in the header.
      final var contentType = asset.contentType();
      final var semicolon = contentType.indexOf(';');
      final var mimeType = semicolon < 0 ? contentType : contentType.substring(0, semicolon).trim();
      RESPONSE_SET_CONTENT_TYPE.invokeExact(response, a.allocateFrom(mimeType));
      final var headers = (MemorySegment) SOUP_HEADERS_NEW.invokeExact(SOUP_MESSAGE_HEADERS_RESPONSE);
      SOUP_HEADERS_APPEND.invokeExact(
          headers, a.allocateFrom("Content-Type"), a.allocateFrom(contentType));
      for (final var header : asset.headers().entrySet()) {
        SOUP_HEADERS_APPEND.invokeExact(
            headers, a.allocateFrom(header.getKey()), a.allocateFrom(header.getValue()));
      }
      // Transfer full: the response owns the headers from here on.
      RESPONSE_SET_HTTP_HEADERS.invokeExact(response, headers);
      REQUEST_FINISH_WITH_RESPONSE.invokeExact(request, response);
      G_OBJECT_UNREF.invokeExact(response);
    }
  }

  /** Reads a NUL-terminated native string, or {@code null}. */
  private static String string(MemorySegment pointer) {
    if (pointer == null || pointer.address() == 0L) {
      return "";
    }
    return pointer.reinterpret(Long.MAX_VALUE).getString(0);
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
