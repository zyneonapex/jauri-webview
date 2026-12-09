package io.avaje.webview.macos;

import static io.avaje.webview.macos.ObjC.ALLOC_CLASS_PAIR;
import static io.avaje.webview.macos.ObjC.CLASS_ADD_METHOD;
import static io.avaje.webview.macos.ObjC.CLASS_CREATE_INSTANCE;
import static io.avaje.webview.macos.ObjC.MSG_SEND_ADDR;
import static io.avaje.webview.macos.ObjC.REGISTER_CLASS_PAIR;
import static io.avaje.webview.macos.ObjC.fromNSString;
import static io.avaje.webview.macos.ObjC.nsString;
import static io.avaje.webview.macos.ObjC.sel;
import static io.avaje.webview.macos.ObjC.send0;
import static io.avaje.webview.macos.ObjC.send2;
import static io.avaje.webview.macos.ObjC.sendVoid0;
import static io.avaje.webview.macos.ObjC.sendVoid1;
import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_LONG;

import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import io.avaje.webview.WebviewAsset;
import io.avaje.webview.WebviewAssetHandler;
import io.avaje.webview.WebviewAssetRequest;

/**
 * App schemes for WKWebView: a {@code WKURLSchemeHandler} synthesized at runtime and set on the
 * {@code WKWebViewConfiguration} with {@code setURLSchemeHandler:forURLScheme:}, which only works
 * before the WKWebView is created.
 *
 * <p>One ObjC class serves every window; each window gets its own instance, and the upcall finds
 * the Java handler by instance. Requests are answered synchronously inside {@code
 * webView:startURLSchemeTask:} with an {@code NSHTTPURLResponse}, so the response headers
 * (Content-Type with charset, Content-Security-Policy) apply.
 *
 * <p>Everything here runs on the main thread.
 */
final class MacAssets {

  /** The logger of the library. */
  private static final System.Logger log = System.getLogger("io.avaje.webview");

  /** Symbol lookup of the native library {@code objc_lib}. */
  private static final SymbolLookup OBJC_LIB =
      SymbolLookup.libraryLookup("libobjc.A.dylib", Arena.global());

  /** {@code objc_getProtocol(const char*) -> Protocol*} */
  private static final MethodHandle GET_PROTOCOL =
      Linker.nativeLinker()
          .downcallHandle(
              OBJC_LIB.find("objc_getProtocol").orElseThrow(),
              FunctionDescriptor.of(ADDRESS, ADDRESS));

  /** {@code class_addProtocol(Class, Protocol*) -> BOOL} */
  private static final MethodHandle CLASS_ADD_PROTOCOL =
      Linker.nativeLinker()
          .downcallHandle(
              OBJC_LIB.find("class_addProtocol").orElseThrow(),
              FunctionDescriptor.of(JAVA_BYTE, ADDRESS, ADDRESS));

  /** {@code [[NSHTTPURLResponse alloc] initWithURL:statusCode:HTTPVersion:headerFields:]} */
  private static final MethodHandle MSG_SEND_HTTP_RESPONSE_INIT =
      Linker.nativeLinker()
          .downcallHandle(
              MSG_SEND_ADDR,
              FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG, ADDRESS, ADDRESS));

  /** {@code [NSData dataWithBytes:length:]} */
  private static final MethodHandle MSG_SEND_DATA_WITH_BYTES =
      Linker.nativeLinker()
          .downcallHandle(
              MSG_SEND_ADDR, FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_LONG));

  /** Java handlers by scheme handler instance address. */
  private static final Map<Long, WebviewAssetHandler> handlers = new ConcurrentHashMap<>();

  /** The synthesized {@code WKURLSchemeHandler} class, created on first use. */
  private static MemorySegment handlerClass;

  /** Not instantiable. */
  private MacAssets() {}

  /**
   * Creates a scheme handler for one window and sets it on the configuration.
   *
   * @param config the {@code WKWebViewConfiguration*}, before the WKWebView is created from it
   * @param scheme the validated scheme
   * @param handler the Java handler
   * @return the scheme handler instance, to pass to {@link #unregister} when the window closes
   */
  static synchronized MemorySegment install(
      MemorySegment config, String scheme, WebviewAssetHandler handler) {
    try (var a = Arena.ofConfined()) {
      final var instance = (MemorySegment) CLASS_CREATE_INSTANCE.invokeExact(handlerClass(a), 0L);
      handlers.put(instance.address(), handler);
      send2(config, sel(a, "setURLSchemeHandler:forURLScheme:"), instance, nsString(a, scheme));
      return instance;
    } catch (final Throwable t) {
      throw new RuntimeException("Failed to register app scheme " + scheme, t);
    }
  }

  /**
   * Forgets the handler of a closed window.
   *
   * @param instance the scheme handler instance from {@link #install}, may be {@code null}
   */
  static void unregister(MemorySegment instance) {
    if (instance != null) {
      handlers.remove(instance.address());
    }
  }

  /**
   * Registers the Objective-C class that implements the scheme handler.
   *
   * @param a the arena that owns the native allocations
   */
  private static MemorySegment handlerClass(Arena a) throws Throwable {
    if (handlerClass != null) {
      return handlerClass;
    }
    final var cls =
        (MemorySegment)
            ALLOC_CLASS_PAIR.invokeExact(
                ObjC.getClass(a, "NSObject"), a.allocateFrom("JauriURLSchemeHandler"), 0L);
    final var protocol = (MemorySegment) GET_PROTOCOL.invokeExact(a.allocateFrom("WKURLSchemeHandler"));
    if (protocol.address() != 0) {
      final var _ = (byte) CLASS_ADD_PROTOCOL.invokeExact(cls, protocol);
    }
    final var lookup = MethodHandles.lookup();
    final var type =
        MethodType.methodType(
            void.class,
            MemorySegment.class,
            MemorySegment.class,
            MemorySegment.class,
            MemorySegment.class);
    final var descriptor = FunctionDescriptor.ofVoid(ADDRESS, ADDRESS, ADDRESS, ADDRESS);
    final var start =
        Linker.nativeLinker()
            .upcallStub(
                lookup.findStatic(MacAssets.class, "onStart", type), descriptor, Arena.global());
    final var stop =
        Linker.nativeLinker()
            .upcallStub(
                lookup.findStatic(MacAssets.class, "onStop", type), descriptor, Arena.global());
    final var _ =
        (byte)
            CLASS_ADD_METHOD.invokeExact(
                cls, sel(a, "webView:startURLSchemeTask:"), start, a.allocateFrom("v@:@@"));
    final var _ =
        (byte)
            CLASS_ADD_METHOD.invokeExact(
                cls, sel(a, "webView:stopURLSchemeTask:"), stop, a.allocateFrom("v@:@@"));
    REGISTER_CLASS_PAIR.invokeExact(cls);
    handlerClass = cls;
    return cls;
  }

  /**
   * {@code webView:startURLSchemeTask:}, answers the request at once.
   *
   * @param self the Objective-C receiver
   * @param cmd the selector being invoked
   */
  @SuppressWarnings("unused")
  private static void onStart(
      MemorySegment self, MemorySegment cmd, MemorySegment webView, MemorySegment task) {
    try (var a = Arena.ofConfined()) {
      final var request = send0(task, sel(a, "request"));
      final var url = send0(request, sel(a, "URL"));
      WebviewAsset asset;
      try {
        final var uri = fromNSString(a, send0(url, sel(a, "absoluteString")));
        var path = fromNSString(a, send0(url, sel(a, "path")));
        if (path.isEmpty()) {
          path = "/";
        }
        var method = fromNSString(a, send0(request, sel(a, "HTTPMethod")));
        if (method.isEmpty()) {
          method = "GET";
        }
        final var handler = handlers.get(self.address());
        asset = handler == null ? null : handler.handle(new WebviewAssetRequest(method, uri, path));
        if (asset == null) {
          asset = WebviewAsset.status(404);
        }
      } catch (final Throwable t) {
        log.log(System.Logger.Level.ERROR, "App scheme request failed", t);
        asset = WebviewAsset.status(500);
      }
      respond(a, task, url, asset);
    } catch (final Throwable t) {
      log.log(System.Logger.Level.ERROR, "Failed to answer app scheme request", t);
    }
  }

  /**
   * {@code webView:stopURLSchemeTask:}; nothing to cancel, every task finishes in onStart.
   *
   * @param self the Objective-C receiver
   * @param cmd the selector being invoked
   */
  @SuppressWarnings("unused")
  private static void onStop(
      MemorySegment self, MemorySegment cmd, MemorySegment webView, MemorySegment task) {}

  /**
   * Writes the response of one request.
   *
   * @param a the arena that owns the native allocations
   * @param url the address to load
   */
  private static void respond(Arena a, MemorySegment task, MemorySegment url, WebviewAsset asset)
      throws Throwable {
    final var fields = send0(ObjC.getClass(a, "NSMutableDictionary"), sel(a, "dictionary"));
    final var setObject = sel(a, "setObject:forKey:");
    send2(fields, setObject, nsString(a, asset.contentType()), nsString(a, "Content-Type"));
    send2(
        fields,
        setObject,
        nsString(a, String.valueOf(asset.body().length)),
        nsString(a, "Content-Length"));
    for (final var header : asset.headers().entrySet()) {
      send2(fields, setObject, nsString(a, header.getValue()), nsString(a, header.getKey()));
    }
    final var response =
        (MemorySegment)
            MSG_SEND_HTTP_RESPONSE_INIT.invokeExact(
                send0(ObjC.getClass(a, "NSHTTPURLResponse"), sel(a, "alloc")),
                sel(a, "initWithURL:statusCode:HTTPVersion:headerFields:"),
                url,
                (long) asset.status(),
                nsString(a, "HTTP/1.1"),
                fields);
    final var body = asset.body();
    final var bytes = a.allocate(Math.max(body.length, 1));
    MemorySegment.copy(body, 0, bytes, JAVA_BYTE, 0, body.length);
    final var data =
        (MemorySegment)
            MSG_SEND_DATA_WITH_BYTES.invokeExact(
                ObjC.getClass(a, "NSData"),
                sel(a, "dataWithBytes:length:"),
                bytes,
                (long) body.length);
    sendVoid1(task, sel(a, "didReceiveResponse:"), response);
    sendVoid1(task, sel(a, "didReceiveData:"), data);
    sendVoid0(task, sel(a, "didFinish"));
    sendVoid0(response, sel(a, "release"));
  }
}
