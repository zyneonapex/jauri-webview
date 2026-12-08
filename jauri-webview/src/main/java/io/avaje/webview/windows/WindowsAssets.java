package io.avaje.webview.windows;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import io.avaje.webview.WebviewAsset;
import io.avaje.webview.WebviewAssetHandler;
import io.avaje.webview.WebviewAssetRequest;

/**
 * App schemes for WebView2. WebView2 can only register real custom schemes while creating the
 * environment, so the app is served from the virtual host {@code https://<scheme>.localhost}
 * instead: a {@code WebResourceRequested} filter on {@code https://<scheme>.localhost/*} catches
 * every request to it before it reaches the network, and {@code CreateWebResourceResponse} answers
 * it from the {@link WebviewAssetHandler}. Being HTTPS, the pages are a secure context, and the
 * response headers (Content-Security-Policy and so on) apply as usual.
 *
 * <p>Everything here runs on the UI thread, inside the event callback.
 */
final class WindowsAssets {

  private static final System.Logger log = System.getLogger("io.avaje.webview");

  /** {@code COREWEBVIEW2_WEB_RESOURCE_CONTEXT_ALL} */
  static final int WEB_RESOURCE_CONTEXT_ALL = 0;

  /** {@code ICoreWebView2WebResourceRequestedEventArgs::get_Request} */
  private static final int ARGS_GET_REQUEST = 3;

  /** {@code ICoreWebView2WebResourceRequestedEventArgs::put_Response} */
  private static final int ARGS_PUT_RESPONSE = 5;

  /** {@code ICoreWebView2WebResourceRequest::get_Uri} */
  private static final int REQUEST_GET_URI = 3;

  /** {@code ICoreWebView2WebResourceRequest::get_Method} */
  private static final int REQUEST_GET_METHOD = 5;

  /** {@code ICoreWebView2Environment::CreateWebResourceResponse} */
  private static final int ENV_CREATE_WEB_RESOURCE_RESPONSE = 4;

  /** {@code IUnknown::Release} */
  private static final int RELEASE = 2;

  /** {@code SHCreateMemStream(const BYTE*, UINT) -> IStream*}, copies the bytes. */
  private static final MethodHandle SH_CREATE_MEM_STREAM =
      Linker.nativeLinker()
          .downcallHandle(
              SymbolLookup.libraryLookup("shlwapi", Arena.global())
                  .find("SHCreateMemStream")
                  .orElseThrow(() -> new UnsatisfiedLinkError("SHCreateMemStream not found")),
              FunctionDescriptor.of(ADDRESS, ADDRESS, JAVA_INT));

  private WindowsAssets() {}

  /**
   * Answers one intercepted request. Failures become {@code 500}; a request this method can't
   * answer at all falls through to the network, which fails for the {@code .localhost} host.
   *
   * @param environment the {@code ICoreWebView2Environment*}
   * @param args the {@code ICoreWebView2WebResourceRequestedEventArgs*}
   * @param handler the handler of the scheme
   */
  static void respond(MemorySegment environment, MemorySegment args, WebviewAssetHandler handler) {
    WebviewAsset asset;
    try {
      final var request = readRequest(args);
      asset = handler.handle(request);
      if (asset == null) {
        asset = WebviewAsset.status(404);
      }
    } catch (final Throwable t) {
      log.log(System.Logger.Level.ERROR, "App scheme request failed", t);
      asset = WebviewAsset.status(500);
    }
    try {
      writeResponse(environment, args, asset);
    } catch (final Throwable t) {
      log.log(System.Logger.Level.ERROR, "Failed to answer app scheme request", t);
    }
  }

  private static WebviewAssetRequest readRequest(MemorySegment args) throws Throwable {
    try (var a = Arena.ofConfined()) {
      final var pRequest = a.allocate(ADDRESS);
      check(
          (int)
              Win32.resolve(args, ARGS_GET_REQUEST, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
                  .invokeExact(args, pRequest),
          "get_Request");
      final var request = pRequest.get(ADDRESS, 0);
      try {
        final var uri = readString(request, REQUEST_GET_URI, a);
        final var method = readString(request, REQUEST_GET_METHOD, a);
        var path = URI.create(uri).getPath();
        if (path == null || path.isEmpty()) {
          path = "/";
        }
        return new WebviewAssetRequest(method.isEmpty() ? "GET" : method, uri, path);
      } finally {
        release(request);
      }
    }
  }

  private static void writeResponse(
      MemorySegment environment, MemorySegment args, WebviewAsset asset) throws Throwable {
    try (var a = Arena.ofConfined()) {
      final var body = asset.body();
      final var data = a.allocate(Math.max(body.length, 1));
      MemorySegment.copy(body, 0, data, JAVA_BYTE, 0, body.length);
      final var stream = (MemorySegment) SH_CREATE_MEM_STREAM.invokeExact(data, body.length);
      if (stream.address() == 0) {
        throw new IllegalStateException("SHCreateMemStream failed");
      }
      try {
        final var headers = new StringBuilder("Content-Type: ").append(asset.contentType());
        for (final var header : asset.headers().entrySet()) {
          headers.append("\r\n").append(header.getKey()).append(": ").append(header.getValue());
        }
        final var pResponse = a.allocate(ADDRESS);
        check(
            (int)
                Win32.resolve(
                        environment,
                        ENV_CREATE_WEB_RESOURCE_RESPONSE,
                        FunctionDescriptor.of(
                            JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, ADDRESS, ADDRESS, ADDRESS))
                    .invokeExact(
                        environment,
                        stream,
                        asset.status(),
                        a.allocateFrom(reason(asset.status()), StandardCharsets.UTF_16LE),
                        a.allocateFrom(headers.toString(), StandardCharsets.UTF_16LE),
                        pResponse),
            "CreateWebResourceResponse");
        final var response = pResponse.get(ADDRESS, 0);
        try {
          check(
              (int)
                  Win32.resolve(
                          args, ARGS_PUT_RESPONSE, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
                      .invokeExact(args, response),
              "put_Response");
        } finally {
          release(response);
        }
      } finally {
        release(stream);
      }
    }
  }

  /** Reads an {@code LPWSTR} out parameter of a getter and frees it with CoTaskMemFree. */
  private static String readString(MemorySegment comObj, int index, Arena a) throws Throwable {
    final var pString = a.allocate(ADDRESS);
    check(
        (int)
            Win32.resolve(comObj, index, FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS))
                .invokeExact(comObj, pString),
        "getter " + index);
    final var string = pString.get(ADDRESS, 0);
    if (string.address() == 0) {
      return "";
    }
    try {
      return string.reinterpret(Integer.MAX_VALUE).getString(0, StandardCharsets.UTF_16LE);
    } finally {
      Win32.coTaskMemFree(string);
    }
  }

  private static void release(MemorySegment comObj) {
    if (comObj == null || comObj.address() == 0) {
      return;
    }
    try {
      final var _ =
          (long) Win32.resolve(comObj, RELEASE, FunctionDescriptor.of(JAVA_LONG, ADDRESS))
              .invokeExact(comObj);
    } catch (final Throwable ignored) {
    }
  }

  private static void check(int hr, String call) {
    if (hr != 0) {
      throw new IllegalStateException(call + " failed: 0x" + Integer.toHexString(hr));
    }
  }

  private static String reason(int status) {
    return switch (status) {
      case 200 -> "OK";
      case 204 -> "No Content";
      case 304 -> "Not Modified";
      case 400 -> "Bad Request";
      case 403 -> "Forbidden";
      case 404 -> "Not Found";
      case 405 -> "Method Not Allowed";
      case 500 -> "Internal Server Error";
      default -> "Status " + status;
    };
  }
}
