package io.avaje.webview.windows;

import static java.lang.foreign.ValueLayout.ADDRESS;
import static java.lang.foreign.ValueLayout.JAVA_BYTE;
import static java.lang.foreign.ValueLayout.JAVA_INT;
import static java.lang.foreign.ValueLayout.JAVA_LONG;
import static java.lang.foreign.ValueLayout.JAVA_SHORT;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import org.jspecify.annotations.Nullable;
import java.lang.foreign.StructLayout;
import java.lang.foreign.SymbolLookup;
import java.lang.invoke.MethodHandle;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

/**
 * Panama FFM downcall handles and helpers for {@code user32}, {@code kernel32}, {@code dwmapi},
 * {@code advapi32}, and {@code ole32}.
 *
 * <p>The {@code WS_*}, {@code WM_*}, {@code SW_*} and {@code SM_*} constants mirror {@code
 * winuser.h}. {@link #MSG_LAYOUT} and {@link #RECT_LAYOUT} carry the x64 layouts of {@code MSG} and
 * {@code RECT}; {@code MINMAXINFO} gets raw byte offsets ({@code MINMAX_*}) instead, since it is
 * only ever written and a full struct descriptor would earn nothing.
 *
 * <p>Wrappers such as {@link #fullscreen}, {@link #applyDarkMode} and {@link #regQueryString} fold
 * several handle calls into one operation and keep {@code invokeExact} boilerplate and checked
 * {@code Throwable} out of the call sites.
 */
final class Win32 {

  /** The native linker that creates the downcall handles and upcall stubs. */
  private static final Linker LINKER = Linker.nativeLinker();
  /** Symbol lookup of the native library {@code user32}. */
  private static final SymbolLookup USER32 = SymbolLookup.libraryLookup("user32", Arena.global());
  /** Symbol lookup of the native library {@code kernel32}. */
  private static final SymbolLookup KERNEL32 =
      SymbolLookup.libraryLookup("kernel32", Arena.global());
  /** Symbol lookup of the native library {@code ntdll}. */
  private static final SymbolLookup NTDLL = SymbolLookup.libraryLookup("ntdll", Arena.global());
  /** Symbol lookup of the native library {@code dwmapi}. */
  private static final SymbolLookup DWMAPI = SymbolLookup.libraryLookup("dwmapi", Arena.global());
  /** Symbol lookup of the native library {@code advapi32}. */
  private static final SymbolLookup ADVAPI32 =
      SymbolLookup.libraryLookup("advapi32", Arena.global());
  /** Symbol lookup of the native library {@code ole32}. */
  private static final SymbolLookup OLE32 = SymbolLookup.libraryLookup("ole32", Arena.global());
  /** Symbol lookup of the native library {@code shell32}. */
  private static final SymbolLookup SHELL32 =
      SymbolLookup.libraryLookup("shell32", Arena.global());

  // Window style / message constants
  /** Win32 constant {@code WS_EX_APPWINDOW}. */
  static final int WS_EX_APPWINDOW = 0x00040000;
  /** Win32 constant {@code WS_OVERLAPPEDWINDOW}. */
  static final int WS_OVERLAPPEDWINDOW = 0x00CF0000;
  /** Win32 constant {@code WS_POPUP}. */
  static final int WS_POPUP = 0x80000000;
  /** Win32 constant {@code WS_CHILD}. */
  static final int WS_CHILD = 0x40000000;
  /** Win32 constant {@code WS_THICKFRAME}. */
  static final int WS_THICKFRAME = 0x00040000;
  /** Win32 constant {@code WS_MAXIMIZEBOX}. */
  static final int WS_MAXIMIZEBOX = 0x00010000;
  /** Win32 constant {@code WS_CAPTION}. */
  static final int WS_CAPTION = 0x00C00000;
  /** Win32 constant {@code WM_NCLBUTTONDOWN}. */
  static final int WM_NCLBUTTONDOWN = 0x00A1;
  /** Win32 constant {@code HTCAPTION}. */
  static final int HTCAPTION = 2;
  /** Win32 constant {@code CW_USEDEFAULT}. */
  static final int CW_USEDEFAULT = 0x80000000;
  /** Win32 constant {@code SW_HIDE}. */
  static final int SW_HIDE = 0;
  /** Win32 constant {@code SW_SHOW}. */
  static final int SW_SHOW = 5;
  /** Win32 constant {@code SW_RESTORE}. */
  static final int SW_RESTORE = 9;
  /** Win32 constant {@code SW_MAXIMIZE}. */
  static final int SW_MAXIMIZE = 3;
  /** Win32 constant {@code SW_MINIMIZE}. */
  static final int SW_MINIMIZE = 6;
  /** Win32 constant {@code WM_DESTROY}. */
  static final int WM_DESTROY = 0x0002;
  /** Win32 constant {@code WM_CLOSE}. */
  static final int WM_CLOSE = 0x0010;
  /** Win32 constant {@code WM_SIZE}. */
  static final int WM_SIZE = 0x0005;
  /** Win32 constant {@code WM_MOVE}. */
  static final int WM_MOVE = 0x0003;
  /** {@code WM_SIZE} {@code wParam} when the window was minimized; the client size is then 0x0. */
  static final int SIZE_MINIMIZED = 1;
  /** Win32 constant {@code WM_QUIT}. */
  static final int WM_QUIT = 0x0012;
  /** Win32 constant {@code WM_ACTIVATE}. */
  static final int WM_ACTIVATE = 0x0006;
  /** Win32 constant {@code WM_GETMINMAXINFO}. */
  static final int WM_GETMINMAXINFO = 0x0024;
  /** Win32 constant {@code WM_MOVING}. */
  static final int WM_MOVING = 0x0216;
  /** Win32 constant {@code WM_NCCALCSIZE}. */
  static final int WM_NCCALCSIZE = 0x0083;
  /** Win32 constant {@code WM_SETTINGCHANGE}. */
  static final int WM_SETTINGCHANGE = 0x001A;
  /** Win32 constant {@code WM_APP}. */
  static final int WM_APP = 0x8000;
  /** Win32 constant {@code WA_INACTIVE}. */
  static final int WA_INACTIVE = 0;
  /** Win32 constant {@code GWL_STYLE}. */
  static final int GWL_STYLE = -16;
  /** Win32 constant {@code SWP_NOSIZE}. */
  static final int SWP_NOSIZE = 0x0001;
  /** Win32 constant {@code SWP_NOMOVE}. */
  static final int SWP_NOMOVE = 0x0002;
  /** Win32 constant {@code SWP_NOZORDER}. */
  static final int SWP_NOZORDER = 0x0004;
  /** Win32 constant {@code SWP_NOACTIVATE}. */
  static final int SWP_NOACTIVATE = 0x0010;
  /** Win32 constant {@code SWP_FRAMECHANGED}. */
  static final int SWP_FRAMECHANGED = 0x0020;
  /** Win32 constant {@code WS_EX_NOREDIRECTBITMAP}. */
  static final int WS_EX_NOREDIRECTBITMAP = 0x00200000;
  /** Win32 constant {@code WM_DPICHANGED}. */
  static final int WM_DPICHANGED = 0x02E0;
  /** Win32 constant {@code SM_CXSCREEN}. */
  static final int SM_CXSCREEN = 0;
  /** Win32 constant {@code SM_CYSCREEN}. */
  static final int SM_CYSCREEN = 1;
  /** Win32 constant {@code DWMWA_USE_IMMERSIVE_DARK_MODE}. */
  static final int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;

  /** {@code DWMWA_SYSTEMBACKDROP_TYPE}, the backdrop attribute of Windows 11 22H2 (build 22621). */
  static final int DWMWA_SYSTEMBACKDROP_TYPE = 38;
  /** {@code DWMWA_MICA_EFFECT}, the undocumented Mica switch of Windows 11 21H2 (build 22000). */
  static final int DWMWA_MICA_EFFECT = 1029;
  /** {@code DWM_SYSTEMBACKDROP_TYPE}: no material. */
  static final int DWMSBT_NONE = 1;
  /** {@code DWM_SYSTEMBACKDROP_TYPE}: Mica. */
  static final int DWMSBT_MAINWINDOW = 2;
  /** {@code DWM_SYSTEMBACKDROP_TYPE}: Acrylic. */
  static final int DWMSBT_TRANSIENTWINDOW = 3;
  /** {@code DWM_SYSTEMBACKDROP_TYPE}: Mica Alt. */
  static final int DWMSBT_TABBEDWINDOW = 4;
  /** First Windows 11 build, the one with the legacy Mica switch. */
  static final int BUILD_WINDOWS_11 = 22000;
  /** First build with {@link #DWMWA_SYSTEMBACKDROP_TYPE}, Windows 11 22H2. */
  static final int BUILD_SYSTEM_BACKDROP = 22621;

  /** Win32 constant {@code DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_WIN11}. */
  static final int DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_WIN11 = 19;
  /** Win32 constant {@code IMAGE_ICON}. */
  static final int IMAGE_ICON = 1;
  /** Win32 constant {@code LR_LOADFROMFILE}. */
  static final int LR_LOADFROMFILE = 0x0010;
  /** Win32 constant {@code ICON_SMALL}. */
  static final int ICON_SMALL = 0;
  /** Win32 constant {@code ICON_BIG}. */
  static final int ICON_BIG = 1;
  /** Win32 constant {@code WM_SETICON}. */
  static final int WM_SETICON = 0x0080;

  // Registry
  /** Win32 constant {@code HKEY_LOCAL_MACHINE}. */
  static final long HKEY_LOCAL_MACHINE = 0x80000002L;
  /** Win32 constant {@code HKEY_CURRENT_USER}. */
  static final long HKEY_CURRENT_USER = 0x80000001L;
  /** Win32 constant {@code KEY_READ}. */
  static final int KEY_READ = 0x20019;
  /** Win32 constant {@code KEY_WOW64_32KEY}. */
  static final int KEY_WOW64_32KEY = 0x0200;
  /** Win32 constant {@code ERROR_SUCCESS}. */
  static final int ERROR_SUCCESS = 0;
  // COM
  /** Win32 constant {@code COINIT_APARTMENTTHREADED}. */
  static final int COINIT_APARTMENTTHREADED = 0x2;

  // COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC = 0
  /** Win32 constant {@code COREWEBVIEW2_MOVE_FOCUS_PROGRAMMATIC}. */
  static final int COREWEBVIEW2_MOVE_FOCUS_PROGRAMMATIC = 0;
  // COREWEBVIEW2_PERMISSION_KIND_CLIPBOARD_READ = 6 (9 is AUTOPLAY)
  /** Win32 constant {@code COREWEBVIEW2_PERMISSION_KIND_CLIPBOARD_READ}. */
  static final int COREWEBVIEW2_PERMISSION_KIND_CLIPBOARD_READ = 6;
  // COREWEBVIEW2_PERMISSION_STATE_ALLOW = 1
  /** Win32 constant {@code COREWEBVIEW2_PERMISSION_STATE_ALLOW}. */
  static final int COREWEBVIEW2_PERMISSION_STATE_ALLOW = 1;

  /// Struct layouts

  /**
   * Memory layout for the Win32 {@code MSG} struct.
   *
   * <p>Used with {@link #GetMessageW} and {@link #DispatchMessageW} in the message pump loop.
   */
  static final StructLayout MSG_LAYOUT =
      MemoryLayout.structLayout(
          ADDRESS.withName("hwnd"),
          JAVA_INT.withName("message"),
          MemoryLayout.paddingLayout(4),
          JAVA_LONG.withName("wParam"),
          JAVA_LONG.withName("lParam"),
          JAVA_INT.withName("time"),
          JAVA_INT.withName("ptX"),
          JAVA_INT.withName("ptY"),
          MemoryLayout.paddingLayout(4));

  /**
   * Memory layout for the Win32 {@code RECT} struct.
   *
   * <p>Used with {@link #GetClientRect} to retrieve the client-area bounds of a window for WebView2
   * controller resize and widget positioning.
   */
  static final StructLayout RECT_LAYOUT =
      MemoryLayout.structLayout(
          JAVA_INT.withName("left"),
          JAVA_INT.withName("top"),
          JAVA_INT.withName("right"),
          JAVA_INT.withName("bottom"));

  /**
   * Byte offsets into a raw {@code MINMAXINFO} buffer (40 bytes, five consecutive {@code POINT}
   * structs, each {@code POINT} = 2 x {@code JAVA_INT}).
   *
   * <p>Written directly into the {@code lParam} pointer of {@code WM_GETMINMAXINFO} to enforce
   * minimum and maximum window dimensions.
   */
  static final long MINMAX_ptMaxSize_x = 8L;

  /** Win32 constant {@code MINMAX_ptMaxSize_y}. */
  static final long MINMAX_ptMaxSize_y = 12L;
  /** Win32 constant {@code MINMAX_ptMinTrack_x}. */
  static final long MINMAX_ptMinTrack_x = 24L;
  /** Win32 constant {@code MINMAX_ptMinTrack_y}. */
  static final long MINMAX_ptMinTrack_y = 28L;
  /** Win32 constant {@code MINMAX_ptMaxTrack_x}. */
  static final long MINMAX_ptMaxTrack_x = 32L;
  /** Win32 constant {@code MINMAX_ptMaxTrack_y}. */
  static final long MINMAX_ptMaxTrack_y = 36L;

  /**
   * {@code RegisterClassExW(WNDCLASSEXW* lpwcx) -> ATOM}
   *
   * <p>Registers a window class from a {@code WNDCLASSEXW} struct.
   */
  static final MethodHandle RegisterClassExW =
      downcall(USER32, "RegisterClassExW", FunctionDescriptor.of(JAVA_SHORT, ADDRESS));

  /** Downcall handle: {@code UnregisterClassW}. */
  static final MethodHandle UnregisterClassW =
      downcall(USER32, "UnregisterClassW", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

  /**
   * {@code CreateWindowExW(dwExStyle, lpClassName, lpWindowName, dwStyle, X, Y, nWidth, nHeight,
   * hWndParent, hMenu, hInstance, lpParam) -> HWND}
   *
   * <p>Creates a window of the registered class. Returns {@code NULL} on failure.
   */
  static final MethodHandle CreateWindowExW =
      downcall(
          USER32,
          "CreateWindowExW",
          FunctionDescriptor.of(
              ADDRESS, JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT,
              ADDRESS, ADDRESS, ADDRESS, ADDRESS));

  /**
   * {@code DefWindowProcW(hWnd, Msg, wParam, lParam) -> LRESULT}
   *
   * <p>The default message handler, which every message a WndProc does not handle has to reach.
   * Skipping it leaves visual glitches such as an unpainted title bar and breaks system behaviour
   * like ALT+F4.
   */
  static final MethodHandle DefWindowProcW =
      downcall(
          USER32,
          "DefWindowProcW",
          FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG));

  /**
   * {@code DestroyWindow(hWnd) -> BOOL}
   *
   * <p>Destroys the window and all child windows. Sends {@code WM_DESTROY} and {@code WM_NCDESTROY}
   * to the window. Must be called from the thread that created the window.
   */
  static final MethodHandle DestroyWindow =
      downcall(USER32, "DestroyWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /**
   * {@code GetMessageW(lpMsg, hWnd, wMsgFilterMin, wMsgFilterMax) -> BOOL}
   *
   * <p>Blocking message pump pull. Returns {@code -1} on error, {@code 0} for {@code WM_QUIT},
   * positive for any other message. Pass {@code NULL}/{@code 0}/{@code 0}/{@code 0} to retrieve all
   * messages for all windows on the calling thread.
   */
  static final MethodHandle GetMessageW =
      downcall(
          USER32,
          "GetMessageW",
          FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT));

  /** {@code TranslateMessage(lpMsg) -> BOOL}. Translates virtual-key messages into characters. */
  static final MethodHandle TranslateMessage =
      downcall(USER32, "TranslateMessage", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /** {@code DispatchMessageW(lpMsg) -> LRESULT}. Routes a message to its window's WndProc. */
  static final MethodHandle DispatchMessageW =
      downcall(USER32, "DispatchMessageW", FunctionDescriptor.of(JAVA_LONG, ADDRESS));

  /**
   * {@code PostMessageW(hWnd, Msg, wParam, lParam) -> BOOL}
   *
   * <p>Posts a message to the target window's thread message queue without waiting for it to be
   * processed. Used to dispatch work from non-UI threads (e.g. posting {@link #WM_APP} to {@code
   * hwndMsg} to trigger {@code pending} queue drain).
   */
  static final MethodHandle PostMessageW =
      downcall(
          USER32,
          "PostMessageW",
          FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG));

  /**
   * {@code PostQuitMessage(nExitCode) -> void}. Posts {@code WM_QUIT} to the calling thread's
   * message queue.
   */
  static final MethodHandle PostQuitMessage =
      downcall(USER32, "PostQuitMessage", FunctionDescriptor.ofVoid(JAVA_INT));

  /**
   * {@code ShowWindow(hWnd, nCmdShow) -> BOOL}. Sets the window's show state ({@code SW_SHOW},
   * {@code SW_MAXIMIZE}, etc.).
   */
  static final MethodHandle ShowWindow =
      downcall(USER32, "ShowWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));

  /**
   * {@code IsWindowVisible(hWnd) -> BOOL}
   */
  static final MethodHandle IsWindowVisible =
    downcall(USER32, "IsWindowVisible", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /**
   * {@code UpdateWindow(hWnd) -> BOOL}. Forces an immediate repaint by sending {@code WM_PAINT}
   * directly.
   */
  static final MethodHandle UpdateWindow =
      downcall(USER32, "UpdateWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /** {@code SetFocus(hWnd) -> HWND}. Sets keyboard focus to the specified window. */
  static final MethodHandle SetFocus =
      downcall(USER32, "SetFocus", FunctionDescriptor.of(ADDRESS, ADDRESS));

  /**
   * {@code EnableWindow(hWnd, bEnable) -> BOOL}
   *
   * <p>Enables or disables mouse/keyboard input to a window. Used to block interaction with a
   * parent window while an owned (modal-style) child window is open.
   */
  static final MethodHandle EnableWindow =
      downcall(USER32, "EnableWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));

  /**
   * {@code SetForegroundWindow(hWnd) -> BOOL}. Brings the window to the foreground and activates
   * it. Used to restore focus to the parent window after a modal-style child window closes.
   */
  static final MethodHandle SetForegroundWindow =
      downcall(USER32, "SetForegroundWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /**
   * {@code GetClientRect(hWnd, lpRect) -> BOOL}
   *
   * <p>Fills a {@link #RECT_LAYOUT} buffer with the client-area dimensions of {@code hWnd}. Client
   * coordinates have their origin at the top-left of the client area, so {@code left} and {@code
   * top} are always zero; only {@code right} and {@code bottom} carry the size.
   */
  static final MethodHandle GetClientRect =
      downcall(USER32, "GetClientRect", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

  /**
   * {@code GetWindowRect(hWnd, lpRect) -> BOOL}
   *
   * <p>Fills a {@link #RECT_LAYOUT} buffer with the screen coordinates of the window, including
   * non-client area (title bar, borders). Used to determine the full window size for centering.
   */
  static final MethodHandle GetWindowRect =
      downcall(USER32, "GetWindowRect", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

  /**
   * {@code SetWindowPos(hWnd, hWndInsertAfter, X, Y, cx, cy, uFlags) -> BOOL}
   *
   * <p>Changes position, size, and/or Z-order of a window.
   */
  static final MethodHandle SetWindowPos =
      downcall(
          USER32,
          "SetWindowPos",
          FunctionDescriptor.of(
              JAVA_INT, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT));

  /**
   * {@code MoveWindow(hWnd, X, Y, nWidth, nHeight, bRepaint) -> BOOL}
   *
   * <p>Moves and resizes a window. Unlike {@link #SetWindowPos}, has no flags parameter. Used for
   * repositioning child windows (the WebView2 widget) to fill the parent client area.
   */
  static final MethodHandle MoveWindow =
      downcall(
          USER32,
          "MoveWindow",
          FunctionDescriptor.of(
              JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT));

  /**
   * {@code GetSystemMetrics(nIndex) -> int}
   *
   * <p>returns screen or system metrics (e.g. {@link #SM_CXSCREEN}).
   */
  static final MethodHandle GetSystemMetrics =
      downcall(USER32, "GetSystemMetrics", FunctionDescriptor.of(JAVA_INT, JAVA_INT));

  /**
   * {@code GetWindowLongW(hWnd, nIndex) -> LONG}
   *
   * <p>Reads a window attribute.
   */
  static final MethodHandle GetWindowLong =
      downcall(USER32, "GetWindowLongW", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));

  /**
   * {@code IsZoomed(hWnd) -> BOOL}
   *
   * <p>Reports whether a window is currently maximized.
   */
  static final MethodHandle IsZoomed =
      downcall(USER32, "IsZoomed", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /**
   * {@code IsIconic(hWnd) -> BOOL}
   *
   * <p>Reports whether a window is currently minimized.
   */
  static final MethodHandle IsIconic =
      downcall(USER32, "IsIconic", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /**
   * {@code SetWindowLongW(hWnd, nIndex, dwNewLong) -> LONG}
   *
   * <p>Writes a 32-bit window attribute.
   */
  static final MethodHandle SetWindowLong =
      downcall(
          USER32, "SetWindowLongW", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT));

  /** {@code USER_DEFAULT_SCREEN_DPI}: the DPI at 100% scaling, used as the client-size baseline. */
  static final int DEFAULT_DPI = 96;

  /**
   * {@code GetDpiForWindow(hWnd) -> UINT}
   *
   * <p>Returns the DPI of the monitor the window is currently on.
   */
  static final MethodHandle GetDpiForWindow =
      downcall(USER32, "GetDpiForWindow", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /** {@code SetThreadDpiAwarenessContext(dpiContext) -> DPI_AWARENESS_CONTEXT} */
  static final MethodHandle SetThreadDpiAwarenessContext =
      USER32
          .find("SetThreadDpiAwarenessContext")
          .map(addr -> LINKER.downcallHandle(addr, FunctionDescriptor.of(ADDRESS, ADDRESS)))
          .orElse(null);

  /**
   * {@code AdjustWindowRectExForDpi(lpRect, dwStyle, bMenu, dwExStyle, dpi) -> BOOL}
   *
   * <p>Expands a client-area rect into the outer window rect that would produce it at a given DPI.
   */
  static final MethodHandle AdjustWindowRectExForDpi =
      downcall(
          USER32,
          "AdjustWindowRectExForDpi",
          FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT));

  /** No capture restriction. */
  static final int WDA_NONE = 0x00;

  /** Captures exclude the window */
  static final int WDA_EXCLUDEFROMCAPTURE = 0x11;

  /**
   * {@code SetWindowDisplayAffinity(hWnd, dwAffinity) -> BOOL}
   *
   * <p>controls whether screen capture can see the window's contents.
   */
  static final MethodHandle SetWindowDisplayAffinity =
      downcall(
          USER32, "SetWindowDisplayAffinity", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));

  /**
   * {@code SetWindowTextW(hWnd, lpString) -> BOOL}
   *
   * <p>sets the window title bar text.
   */
  static final MethodHandle SetWindowTextW =
      downcall(USER32, "SetWindowTextW", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

  /**
   * {@code InvalidateRect(hWnd, lpRect, bErase) -> BOOL} marks a region dirty, triggering a
   * repaint.
   */
  static final MethodHandle InvalidateRect =
      downcall(
          USER32, "InvalidateRect", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));

  /**
   * {@code LoadImageW(hInst, name, type, cx, cy, fuLoad) -> HANDLE}
   *
   * <p>Loads an image resource. With {@link #IMAGE_ICON} and {@link #LR_LOADFROMFILE}, loads an
   * {@code .ico} file from disk at the given pixel dimensions. Returns {@code NULL} on failure.
   */
  static final MethodHandle LoadImageW =
      downcall(
          USER32,
          "LoadImageW",
          FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT));

  /**
   * {@code SendMessageW(hWnd, Msg, wParam, lParam) -> LRESULT}.
   *
   * <p>Sends a message synchronously. Used to set the window icon via {@link #WM_SETICON}.
   */
  static final MethodHandle SendMessageW =
      downcall(
          USER32,
          "SendMessageW",
          FunctionDescriptor.of(JAVA_LONG, ADDRESS, JAVA_INT, JAVA_LONG, ADDRESS));

  /**
   * {@code ReleaseCapture() -> BOOL}
   *
   * <p>Releases the current mouse capture, which has to happen before a synthetic {@link
   * #WM_NCLBUTTONDOWN} with {@link #HTCAPTION} can start a native window-move loop. While the
   * window still holds capture from the original client-area click it ignores the fake non-client
   * one.
   */
  static final MethodHandle ReleaseCapture =
      downcall(USER32, "ReleaseCapture", FunctionDescriptor.of(JAVA_INT));

  /**
   * {@code GetModuleHandleW(lpModuleName) -> HMODULE}
   *
   * <p>Returns the module handle for the current process when passed {@code NULL}.
   */
  static final MethodHandle GetModuleHandleW =
      downcall(KERNEL32, "GetModuleHandleW", FunctionDescriptor.of(ADDRESS, ADDRESS));

  /**
   * {@code LoadLibraryW(lpLibFileName) -> HMODULE}
   *
   * <p>Loads a DLL into the calling process. Used to load {@code EmbeddedBrowserWebView.dll} from
   * the Edge installation directory when {@code WebView2Loader.dll} is not available.
   */
  static final MethodHandle LoadLibraryW =
      downcall(KERNEL32, "LoadLibraryW", FunctionDescriptor.of(ADDRESS, ADDRESS));

  /**
   * {@code GetProcAddress(hModule, lpProcName) -> FARPROC}
   *
   * <p>Resolves an exported function address from a loaded module. Used to locate {@code
   * CreateWebViewEnvironmentWithOptionsInternal} inside the embedded Edge DLL.
   */
  static final MethodHandle GetProcAddress =
      downcall(KERNEL32, "GetProcAddress", FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS));

  /**
   * {@code DwmSetWindowAttribute(hwnd, dwAttribute, pvAttribute, cbAttribute) -> HRESULT}
   *
   * <p>Sets a Desktop Window Manager attribute on the window. Used with {@link
   * #DWMWA_USE_IMMERSIVE_DARK_MODE} (value 20, Windows 11+) to apply the system dark theme to the
   * window's non-client area. Falls back to attribute 19 on pre-Windows-11.
   *
   * <p>{@code pvAttribute} is a pointer to a {@code DWORD} value, not the value itself; {@code
   * cbAttribute} must be {@code sizeof(DWORD)} (4).
   */
  static final MethodHandle DwmSetWindowAttr =
      downcall(
          DWMAPI,
          "DwmSetWindowAttribute",
          FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));

  /**
   * {@code DwmExtendFrameIntoClientArea(hwnd, pMarInset) -> HRESULT}
   *
   * <p>Lets the frame, and with it the system backdrop, reach into the client area. {@code
   * pMarInset} points to a {@code MARGINS} of four ints; {@code -1} everywhere extends it over the
   * whole window.
   */
  static final MethodHandle DwmExtendFrameIntoClientArea =
      downcall(
          DWMAPI,
          "DwmExtendFrameIntoClientArea",
          FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS));

  /** {@code DwmGetWindowAttribute(hwnd, attribute, pvAttribute, cbAttribute) -> HRESULT} */
  static final MethodHandle DwmGetWindowAttr =
      downcall(
          DWMAPI,
          "DwmGetWindowAttribute",
          FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, ADDRESS, JAVA_INT));

  /**
   * {@code DwmDefWindowProc(hwnd, msg, wParam, lParam, plResult) -> BOOL}
   *
   * <p>Lets the Desktop Window Manager answer the messages for its caption buttons: hit testing,
   * hover and click. Returns non-zero if it handled the message, with the answer in {@code
   * plResult}.
   */
  static final MethodHandle DwmDefWindowProc =
      downcall(
          DWMAPI,
          "DwmDefWindowProc",
          FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT, JAVA_LONG, JAVA_LONG, ADDRESS));

  /** {@code DWMWA_CAPTION_BUTTON_BOUNDS}: the area of the caption buttons, relative to the window. */
  static final int DWMWA_CAPTION_BUTTON_BOUNDS = 5;

  /** Win32 constant {@code WS_SYSMENU}: the window has the system menu and the caption buttons. */
  static final int WS_SYSMENU = 0x00080000;

  /** Win32 constant {@code WM_NCHITTEST}. */
  static final int WM_NCHITTEST = 0x0084;

  /** Win32 constant {@code WM_NCMOUSEMOVE}. */
  static final int WM_NCMOUSEMOVE = 0x00A0;

  /** Win32 constant {@code WM_NCLBUTTONUP}. */
  static final int WM_NCLBUTTONUP = 0x00A2;

  /** Win32 constant {@code WM_NCMOUSELEAVE}. */
  static final int WM_NCMOUSELEAVE = 0x02A2;

  private static final SymbolLookup GDI32 = SymbolLookup.libraryLookup("gdi32", Arena.global());

  /** {@code CreateRectRgn(left, top, right, bottom) -> HRGN} */
  static final MethodHandle CreateRectRgn =
      downcall(
          GDI32,
          "CreateRectRgn",
          FunctionDescriptor.of(ADDRESS, JAVA_INT, JAVA_INT, JAVA_INT, JAVA_INT));

  /** {@code CombineRgn(hrgnDest, hrgnSrc1, hrgnSrc2, mode) -> int}; mode {@code 4} is {@code RGN_DIFF}. */
  static final MethodHandle CombineRgn =
      downcall(
          GDI32, "CombineRgn", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, ADDRESS, JAVA_INT));

  /** {@code DeleteObject(ho) -> BOOL} */
  static final MethodHandle DeleteObject =
      downcall(GDI32, "DeleteObject", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /** {@code SetWindowRgn(hWnd, hRgn, bRedraw) -> int}; the system owns the region afterwards. */
  static final MethodHandle SetWindowRgn =
      downcall(USER32, "SetWindowRgn", FunctionDescriptor.of(JAVA_INT, ADDRESS, ADDRESS, JAVA_INT));

  /**
   * {@code RtlGetVersion(lpVersionInformation) -> NTSTATUS}
   *
   * <p>Reports the real Windows version. Unlike {@code GetVersionEx} it is not capped by the
   * application manifest.
   */
  static final MethodHandle RtlGetVersion =
      downcall(NTDLL, "RtlGetVersion", FunctionDescriptor.of(JAVA_INT, ADDRESS));

  /**
   * {@code RegOpenKeyExW(hKey, lpSubKey, ulOptions, samDesired, phkResult) -> LSTATUS}
   *
   * <p>Opens a registry key for reading.
   */
  static final MethodHandle RegOpenKeyExW =
      downcall(
          ADVAPI32,
          "RegOpenKeyExW",
          FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, JAVA_INT, JAVA_INT, ADDRESS));

  /**
   * {@code RegQueryValueExW(hKey, lpValueName, lpReserved, lpType, lpData, lpcbData) -> LSTATUS}
   *
   * <p>Reads a registry value.
   */
  static final MethodHandle RegQueryValueExW =
      downcall(
          ADVAPI32,
          "RegQueryValueExW",
          FunctionDescriptor.of(JAVA_INT, JAVA_LONG, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS));

  /**
   * {@code RegCloseKey(hKey) -> LSTATUS}
   *
   * <p>Closes a registry key handle opened by {@link #RegOpenKeyExW}.
   */
  static final MethodHandle RegCloseKey =
      downcall(ADVAPI32, "RegCloseKey", FunctionDescriptor.of(JAVA_INT, JAVA_LONG));

  /**
   * {@code CoInitializeEx(pvReserved, dwCoInit) -> HRESULT}
   *
   * <p>Initializes COM on the calling thread. Must be called before any WebView2 COM operations.
   * {@link #COINIT_APARTMENTTHREADED} creates a Single-Threaded Apartment (STA), which WebView2
   * requires. Returns {@code S_OK} (0) on first init, {@code S_FALSE} (1) if already initialized as
   * STA, or {@code RPC_E_CHANGED_MODE} if the thread is already an MTA.
   */
  static final MethodHandle CoInitializeEx =
      downcall(OLE32, "CoInitializeEx", FunctionDescriptor.of(JAVA_INT, ADDRESS, JAVA_INT));

  /**
   * {@code CoTaskMemFree(pv) -> void}
   *
   * <p>Frees a buffer allocated by COM (e.g. BSTR/LPWSTR outputs from WebView2 callback arguments).
   * Must be called after consuming the string to avoid a native heap leak.
   */
  static final MethodHandle CoTaskMemFree =
      downcall(OLE32, "CoTaskMemFree", FunctionDescriptor.ofVoid(ADDRESS));

  /**
   * {@code ShellExecuteW(hwnd, lpOperation, lpFile, lpParameters, lpDirectory, nShowCmd) ->
   * HINSTANCE}. The result is not a real handle: values above 32 mean success.
   */
  static final MethodHandle ShellExecuteW =
      downcall(
          SHELL32,
          "ShellExecuteW",
          FunctionDescriptor.of(ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, ADDRESS, JAVA_INT));

  /** Looks up a native symbol and binds it to a downcall handle. */
  private static MethodHandle downcall(SymbolLookup lib, String sym, FunctionDescriptor desc) {
    return LINKER.downcallHandle(
        lib.find(sym).orElseThrow(() -> new UnsatisfiedLinkError("Symbol not found: " + sym)),
        desc);
  }

  /** Returns the {@code HMODULE} for the current process (equivalent to passing {@code NULL}). */
  static MemorySegment getModuleHandle() {
    try {
      return (MemorySegment) GetModuleHandleW.invokeExact(MemorySegment.NULL);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Posts {@code WM_QUIT} with {@code code} to the calling thread's message queue, breaking the
   * pump loop.
   */
  static void postQuitMessage(int code) {
    try {
      PostQuitMessage.invokeExact(code);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Sets the show state of {@code hwnd} to {@code cmd} ({@code SW_SHOW}, {@code SW_MAXIMIZE},
   * etc.).
   *
   * @param cmd the selector being invoked
   */
  static void showWindow(MemorySegment hwnd, int cmd) {
    try {
      final var _ = (int) ShowWindow.invokeExact(hwnd, cmd);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /** Returns {@code true} if {@code hwnd} is currently maximized. */
  static boolean isZoomed(MemorySegment hwnd) {
    try {
      return (int) IsZoomed.invokeExact(hwnd) != 0;
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /** Returns {@code true} if {@code hwnd} is currently minimized. */
  static boolean isIconic(MemorySegment hwnd) {
    try {
      return (int) IsIconic.invokeExact(hwnd) != 0;
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /** Returns {@code true} if {@code hwnd} is currently hidden. */
  static boolean isHidden(MemorySegment hwnd) {
    try {
      return (int) IsWindowVisible.invokeExact(hwnd) == 0;
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Enables or disables mouse/keyboard input to {@code hwnd}. Passing {@code false} blocks the
   * window from receiving input (clicks produce the system "ding") until re-enabled.
   */
  static void enableWindow(MemorySegment hwnd, boolean enable) {
    try {
      final var _ = (int) EnableWindow.invokeExact(hwnd, enable ? 1 : 0);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /** Brings {@code hwnd} to the foreground and activates it. */
  static void setForegroundWindow(MemorySegment hwnd) {
    try {
      final var _ = (int) SetForegroundWindow.invokeExact(hwnd);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Sets the display affinity of {@code hwnd}.
   *
   * @return {@code true} if Windows accepted the affinity
   */
  static boolean setWindowDisplayAffinity(MemorySegment hwnd, int affinity) {
    try {
      return (int) SetWindowDisplayAffinity.invokeExact(hwnd, affinity) != 0;
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Sets the title bar text of {@code hwnd} to {@code title} (UTF-16LE encoded).
   *
   * @param title the window title
   */
  static void setWindowText(MemorySegment hwnd, String title) {
    try (var a = Arena.ofConfined()) {
      final var _ =
          (int) SetWindowTextW.invokeExact(hwnd, a.allocateFrom(title, StandardCharsets.UTF_16LE));
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Centers {@code hwnd} relative to {@code parentHwnd} when it is non-null, or relative to the
   * primary screen when {@code parentHwnd} is null/zero. Called once after initial sizing so that
   * the window appears at the expected position when it is first shown.
   */
  static void centerWindow(MemorySegment hwnd, MemorySegment parentHwnd) {
    try (var a = Arena.ofConfined()) {
      final var winRect = a.allocate(RECT_LAYOUT);
      final var _ = (int) GetWindowRect.invokeExact(hwnd, winRect);
      final int w = winRect.get(JAVA_INT, 8) - winRect.get(JAVA_INT, 0);
      final int h = winRect.get(JAVA_INT, 12) - winRect.get(JAVA_INT, 4);
      final int refX, refY, refW, refH;
      if (parentHwnd.address() != 0) {
        final var parentRect = a.allocate(RECT_LAYOUT);
        final var _ = (int) GetWindowRect.invokeExact(parentHwnd, parentRect);
        refX = parentRect.get(JAVA_INT, 0);
        refY = parentRect.get(JAVA_INT, 4);
        refW = parentRect.get(JAVA_INT, 8) - refX;
        refH = parentRect.get(JAVA_INT, 12) - refY;
      } else {
        refX = 0;
        refY = 0;
        refW = (int) GetSystemMetrics.invokeExact(SM_CXSCREEN);
        refH = (int) GetSystemMetrics.invokeExact(SM_CYSCREEN);
      }
      final int x = refX + (refW - w) / 2;
      final int y = refY + (refH - h) / 2;
      final var _ =
          (int)
              SetWindowPos.invokeExact(
                  hwnd, MemorySegment.NULL, x, y, 0, 0, SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOSIZE);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Returns the client-area bounds of {@code hwnd} as a {@link #RECT_LAYOUT} segment allocated from
   * {@code a}. {@code left} and {@code top} are always zero; use {@code right} and {@code bottom}
   * for width and height.
   *
   * @param a the arena that owns the native allocations
   */
  static MemorySegment getClientRect(MemorySegment hwnd, Arena a) {
    final var rect = a.allocate(RECT_LAYOUT);
    try {
      final var _ = (int) GetClientRect.invokeExact(hwnd, rect);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
    return rect;
  }

  /**
   * Converts a logical client-area size (at 96 DPI baseline) into the outer window size {@link
   * #SetWindowPos} expects, scaling to the window's current monitor DPI first.
   *
   * @param width the initial width in pixels
   * @param height the initial height in pixels
   */
  static int[] frameSize(MemorySegment hwnd, int width, int height) {
    try (var a = Arena.ofConfined()) {
      final var dpi = (int) GetDpiForWindow.invokeExact(hwnd);
      final var scaledWidth = width * dpi / DEFAULT_DPI;
      final var scaledHeight = height * dpi / DEFAULT_DPI;
      final var style = (int) GetWindowLong.invokeExact(hwnd, GWL_STYLE);
      final var rect = a.allocate(RECT_LAYOUT);
      rect.set(JAVA_INT, 8, scaledWidth);
      rect.set(JAVA_INT, 12, scaledHeight);
      final var _ = (int) AdjustWindowRectExForDpi.invokeExact(rect, style, 0, 0, dpi);
      final var frameWidth = rect.get(JAVA_INT, 8) - rect.get(JAVA_INT, 0);
      final var frameHeight = rect.get(JAVA_INT, 12) - rect.get(JAVA_INT, 4);
      return new int[] {frameWidth, frameHeight};
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Switches {@code hwnd} to borderless fullscreen by stripping {@link #WS_OVERLAPPEDWINDOW} from
   * the window style and covering the entire primary monitor via {@link #SetWindowPos}.
   */
  static void fullscreen(MemorySegment hwnd) {
    try (var _ = Arena.ofConfined()) {
      final var screenW = (int) GetSystemMetrics.invokeExact(SM_CXSCREEN);
      final var screenH = (int) GetSystemMetrics.invokeExact(SM_CYSCREEN);
      final var style = (int) GetWindowLong.invokeExact(hwnd, GWL_STYLE);
      final var _ = (int) SetWindowLong.invokeExact(hwnd, GWL_STYLE, style & ~WS_OVERLAPPEDWINDOW);
      final var _ =
          (int)
              SetWindowPos.invokeExact(
                  hwnd,
                  MemorySegment.NULL,
                  0,
                  0,
                  screenW,
                  screenH,
                  SWP_NOZORDER | SWP_FRAMECHANGED);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Begins a native window-move loop for {@code hwnd}, as if the user had clicked and dragged the
   * title bar. Releases the current mouse capture first, then sends a synthetic {@link
   * #WM_NCLBUTTONDOWN} with {@link #HTCAPTION}, which {@code DefWindowProc} handles by entering the
   * standard move loop for as long as the mouse button stays down.
   */
  static void startWindowDrag(MemorySegment hwnd) {
    try {
      final var _ = (int) ReleaseCapture.invokeExact();
      final var _ =
          (long)
              SendMessageW.invokeExact(
                  hwnd, WM_NCLBUTTONDOWN, (long) HTCAPTION, MemorySegment.NULL);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Applies or removes the immersive dark-mode DWM attribute on {@code hwnd}. Tries attribute 20
   * (Windows 11+) first; if that returns a non-zero HRESULT, falls back to attribute 19 (Windows 10
   * build 1903+). Triggers an immediate repaint via {@link #InvalidateRect}.
   */
  static void applyDarkMode(MemorySegment hwnd, boolean dark) {
    try (var a = Arena.ofConfined()) {
      final var val = a.allocate(JAVA_INT);
      val.set(JAVA_INT, 0, dark ? 1 : 0);
      final var hr =
          (int)
              DwmSetWindowAttr.invokeExact(
                  hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, val, (int) JAVA_INT.byteSize());
      if (hr != 0) {
        final var _ =
            (int)
                DwmSetWindowAttr.invokeExact(
                    hwnd,
                    DWMWA_USE_IMMERSIVE_DARK_MODE_BEFORE_WIN11,
                    val,
                    (int) JAVA_INT.byteSize());
      }
      final var _ = (int) InvalidateRect.invokeExact(hwnd, MemorySegment.NULL, 0);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  private static final int DWMWA_WINDOW_CORNER_PREFERENCE = 33;
  private static final int DWMWA_BORDER_COLOR = 34;
  private static final int DWMWA_CAPTION_COLOR = 35;
  private static final int DWMWA_TEXT_COLOR = 36;
  /** {@code DWMWA_COLOR_DEFAULT}: the color the system would pick. */
  private static final int DWM_COLOR_DEFAULT = 0xFFFFFFFF;

  /** Colors of the title bar and border, {@code null} for the colors of the system. */
  static void applyTitleBar(
      MemorySegment hwnd, @Nullable Integer caption, @Nullable Integer text, @Nullable Integer border) {
    if (buildNumber() < BUILD_WINDOWS_11) {
      return;
    }
    setDwmInt(hwnd, DWMWA_CAPTION_COLOR, colorRef(caption));
    setDwmInt(hwnd, DWMWA_TEXT_COLOR, colorRef(text));
    setDwmInt(hwnd, DWMWA_BORDER_COLOR, colorRef(border));
  }

  /** The corner preference of the window, {@code 0} default, {@code 1} square, {@code 2} round, {@code 3} small. */
  static void applyCornerPreference(MemorySegment hwnd, int preference) {
    if (buildNumber() >= BUILD_WINDOWS_11) {
      setDwmInt(hwnd, DWMWA_WINDOW_CORNER_PREFERENCE, preference);
    }
  }

  /** {@code 0xRRGGBB} as the {@code 0x00BBGGRR} that Windows takes. */
  private static int colorRef(@Nullable Integer rgb) {
    if (rgb == null) {
      return DWM_COLOR_DEFAULT;
    }
    final var v = rgb;
    return ((v & 0xFF) << 16) | (v & 0xFF00) | ((v >> 16) & 0xFF);
  }

  private static void setDwmInt(MemorySegment hwnd, int attribute, int value) {
    try (var a = Arena.ofConfined()) {
      final var val = a.allocate(JAVA_INT);
      val.set(JAVA_INT, 0, value);
      final var _ =
          (int) DwmSetWindowAttr.invokeExact(hwnd, attribute, val, (int) JAVA_INT.byteSize());
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /** Extends the frame, and with it the buttons of the system, {@code top} pixels into the window. */
  static void extendFrameTop(MemorySegment hwnd, int top) {
    try (var a = Arena.ofConfined()) {
      // MARGINS{cxLeftWidth, cxRightWidth, cyTopHeight, cyBottomHeight}
      final var margins = a.allocate(16);
      margins.set(JAVA_INT, 8, top);
      final var _ = (int) DwmExtendFrameIntoClientArea.invokeExact(hwnd, margins);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * The area of the caption buttons in pixels, relative to the window.
   *
   * @return {@code {left, top, right, bottom}}, or {@code null} if the system does not tell
   */
  static int @Nullable [] captionButtonBounds(MemorySegment hwnd) {
    try (var a = Arena.ofConfined()) {
      final var rect = a.allocate(RECT_LAYOUT);
      final var hr =
          (int) DwmGetWindowAttr.invokeExact(hwnd, DWMWA_CAPTION_BUTTON_BOUNDS, rect, 16);
      if (hr != 0) {
        return null;
      }
      return new int[] {
        rect.get(JAVA_INT, 0), rect.get(JAVA_INT, 4), rect.get(JAVA_INT, 8), rect.get(JAVA_INT, 12)
      };
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /** The Windows build number, {@code 0} until read. */
  private static volatile int buildNumber;

  /**
   * Returns the build number of Windows, for example {@code 22631} for Windows 11 23H2. Read once
   * through {@code RtlGetVersion}.
   *
   * @return the build number, or {@code 0} if the system does not tell
   */
  static int buildNumber() {
    var build = buildNumber;
    if (build == 0) {
      try (var a = Arena.ofConfined()) {
        // OSVERSIONINFOW: size, major, minor, build, platform id, then a 128 wchar service pack
        final var info = a.allocate(276);
        info.set(JAVA_INT, 0, 276);
        if ((int) RtlGetVersion.invokeExact(info) == 0) {
          build = info.get(JAVA_INT, 12);
        }
      } catch (final Throwable t) {
        build = 0;
      }
      buildNumber = build;
    }
    return build;
  }

  /**
   * Tells whether this Windows draws {@code backdrop}.
   *
   * @param backdrop the material
   * @return {@code true} for {@code NONE}, for everything on Windows 11 22H2 or newer, and for Mica
   *     on Windows 11 21H2
   */
  static boolean backdropSupported(io.avaje.webview.Backdrop backdrop) {
    return switch (backdrop) {
      case NONE -> true;
      case AUTO, MICA -> buildNumber() >= BUILD_WINDOWS_11;
      case MICA_ALT, ACRYLIC -> buildNumber() >= BUILD_SYSTEM_BACKDROP;
      default -> false; // the macOS materials
    };
  }

  /**
   * Shows a system backdrop behind {@code hwnd}. Windows 11 22H2 and newer take the backdrop type
   * attribute, Windows 11 21H2 only has the legacy Mica switch. In both cases the frame is
   * extended over the whole client area, because the material otherwise stays in the title bar.
   *
   * @param hwnd the window
   * @param backdrop the material, {@code NONE} removes it
   * @return {@code false} if Windows rejected the attribute, {@code true} once it is in place
   */
  static boolean applyBackdrop(MemorySegment hwnd, io.avaje.webview.Backdrop backdrop) {
    final var build = buildNumber();
    try (var a = Arena.ofConfined()) {
      final var value = a.allocate(JAVA_INT);
      final int hr;
      if (build >= BUILD_SYSTEM_BACKDROP) {
        value.set(
            JAVA_INT,
            0,
            switch (backdrop) {
              case NONE -> DWMSBT_NONE;
              case AUTO, MICA -> DWMSBT_MAINWINDOW;
              case MICA_ALT -> DWMSBT_TABBEDWINDOW;
              case ACRYLIC -> DWMSBT_TRANSIENTWINDOW;
              default -> DWMSBT_NONE; // the macOS materials never get here
            });
        hr =
            (int)
                DwmSetWindowAttr.invokeExact(
                    hwnd, DWMWA_SYSTEMBACKDROP_TYPE, value, (int) JAVA_INT.byteSize());
      } else if (build >= BUILD_WINDOWS_11
          && (backdrop == io.avaje.webview.Backdrop.NONE
              || backdrop == io.avaje.webview.Backdrop.AUTO
              || backdrop == io.avaje.webview.Backdrop.MICA)) {
        value.set(JAVA_INT, 0, backdrop == io.avaje.webview.Backdrop.NONE ? 0 : 1);
        hr =
            (int)
                DwmSetWindowAttr.invokeExact(
                    hwnd, DWMWA_MICA_EFFECT, value, (int) JAVA_INT.byteSize());
      } else {
        return backdrop == io.avaje.webview.Backdrop.NONE;
      }
      if (hr != 0) {
        return false;
      }
      // MARGINS{cxLeftWidth, cxRightWidth, cyTopHeight, cyBottomHeight}
      final var margins = a.allocate(16);
      final var inset = backdrop == io.avaje.webview.Backdrop.NONE ? 0 : -1;
      for (var i = 0; i < 4; i++) {
        margins.set(JAVA_INT, i * 4L, inset);
      }
      final var _ = (int) DwmExtendFrameIntoClientArea.invokeExact(hwnd, margins);
      final var _ = (int) InvalidateRect.invokeExact(hwnd, MemorySegment.NULL, 0);
      return true;
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Loads an {@code .ico} file from {@code iconPath} at 32×32 and 16×16 and sends {@link
   * #WM_SETICON} to {@code hwnd} for each size. Does nothing if {@link #LoadImageW} returns a null
   * handle for either size.
   */
  static void setIcon(MemorySegment hwnd, java.nio.file.Path iconPath) {
    try (var a = Arena.ofConfined()) {
      final var pathSeg =
          a.allocateFrom(iconPath.toAbsolutePath().toString(), StandardCharsets.UTF_16LE);
      final var big =
          (MemorySegment)
              LoadImageW.invokeExact(
                  MemorySegment.NULL, pathSeg, IMAGE_ICON, 32, 32, LR_LOADFROMFILE);
      final var small =
          (MemorySegment)
              LoadImageW.invokeExact(
                  MemorySegment.NULL, pathSeg, IMAGE_ICON, 16, 16, LR_LOADFROMFILE);
      if (big.address() != 0) {
        final var _ = (long) SendMessageW.invokeExact(hwnd, WM_SETICON, (long) ICON_BIG, big);
      }
      if (small.address() != 0) {
        final var _ = (long) SendMessageW.invokeExact(hwnd, WM_SETICON, (long) ICON_SMALL, small);
      }
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Reads a {@code REG_SZ} string value from the registry, or returns {@code null} on any error.
   *
   * <p>Two calls: one with a null buffer to learn the byte count, then one with a buffer that
   * size to read the value. The key is closed in a {@code finally} either way.
   *
   * @param rootKey predefined key constant ({@link #HKEY_LOCAL_MACHINE} or {@link
   *     #HKEY_CURRENT_USER})
   * @param subKey registry subkey path
   * @param valueName name of the string value to read
   * @return the decoded UTF-16LE string with trailing nulls stripped, or {@code null} on error
   */
  static String regQueryString(long rootKey, String subKey, String valueName) {
    try (var a = Arena.ofConfined()) {
      final var pKey = a.allocate(JAVA_LONG);
      var status =
          (int)
              RegOpenKeyExW.invokeExact(
                  rootKey,
                  a.allocateFrom(subKey, StandardCharsets.UTF_16LE),
                  0,
                  KEY_READ | KEY_WOW64_32KEY,
                  pKey);
      if (status != ERROR_SUCCESS) {
        return null;
      }
      final var hkey = pKey.get(JAVA_LONG, 0);
      try {
        final var cbData = a.allocate(JAVA_INT);
        cbData.set(JAVA_INT, 0, 0);
        // First call: get buffer size
        final var _ =
            (int)
                RegQueryValueExW.invokeExact(
                    hkey,
                    a.allocateFrom(valueName, StandardCharsets.UTF_16LE),
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    cbData);
        final var bufSize = cbData.get(JAVA_INT, 0);
        if (bufSize <= 0) {
          return null;
        }
        final var buf = a.allocate(bufSize);
        cbData.set(JAVA_INT, 0, bufSize);
        status =
            (int)
                RegQueryValueExW.invokeExact(
                    hkey,
                    a.allocateFrom(valueName, StandardCharsets.UTF_16LE),
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    buf,
                    cbData);
        if (status != ERROR_SUCCESS) {
          return null;
        }
        // UTF-16LE, strip trailing nulls
        return buf.reinterpret(bufSize)
            .getString(0, StandardCharsets.UTF_16LE)
            .stripTrailing()
            .replace("\0", "");
      } finally {
        final var _ = (int) RegCloseKey.invokeExact(hkey);
      }
    } catch (final Throwable t) {
      return null;
    }
  }

  /** Reads a {@code REG_DWORD} value from the registry, or returns {@code -1} on any error. */
  static int regQueryDword(long rootKey, String subKey, String valueName) {
    try (var a = Arena.ofConfined()) {
      final var pKey = a.allocate(JAVA_LONG);
      var status =
          (int)
              RegOpenKeyExW.invokeExact(
                  rootKey,
                  a.allocateFrom(subKey, StandardCharsets.UTF_16LE),
                  0,
                  KEY_READ | KEY_WOW64_32KEY,
                  pKey);
      if (status != ERROR_SUCCESS) {
        return -1;
      }
      final var hkey = pKey.get(JAVA_LONG, 0);
      try {
        final var buf = a.allocate(JAVA_INT);
        final var cbData = a.allocate(JAVA_INT);
        cbData.set(JAVA_INT, 0, 4);
        status =
            (int)
                RegQueryValueExW.invokeExact(
                    hkey,
                    a.allocateFrom(valueName, StandardCharsets.UTF_16LE),
                    MemorySegment.NULL,
                    MemorySegment.NULL,
                    buf,
                    cbData);
        if (status != ERROR_SUCCESS) {
          return -1;
        }
        return buf.get(JAVA_INT, 0);
      } finally {
        final var _ = (int) RegCloseKey.invokeExact(hkey);
      }
    } catch (final Throwable t) {
      return -1;
    }
  }

  /**
   * Initializes COM on the calling thread as a Single-Threaded Apartment (STA).
   *
   * <p>WebView2 needs STA. The HRESULT is logged to stdout: {@code S_OK} (0x0) for a first init on
   * this thread, {@code S_FALSE} (0x1) for an existing STA, which is fine to continue on, and
   * {@code RPC_E_CHANGED_MODE} (0x80010106) when the thread is already MTA, which is a bug.
   */
  static void coInitialize() {
    try {
      final var _ = (int) CoInitializeEx.invokeExact(MemorySegment.NULL, COINIT_APARTMENTTHREADED);
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /** Sets the calling thread's DPI awareness to Per-Monitor V2 so that {@link #GetDpiForWindow} */
  static void enablePerMonitorDpiAwareness() {
    if (SetThreadDpiAwarenessContext == null) {
      return;
    }
    try {
      // DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2 = (HANDLE)-4
      final var _ =
          (MemorySegment) SetThreadDpiAwarenessContext.invokeExact(MemorySegment.ofAddress(-4L));
    } catch (final Throwable ignored) {
    }
  }

  /**
   * Opens {@code target} with its registered application, the way double-clicking it in Explorer
   * would.
   *
   * @throws UncheckedIOException if Windows reports that it couldn't
   */
  static void shellOpen(String target) {
    try (var a = Arena.ofConfined()) {
      final var result =
          (MemorySegment)
              ShellExecuteW.invokeExact(
                  MemorySegment.NULL,
                  a.allocateFrom("open", StandardCharsets.UTF_16LE),
                  a.allocateFrom(target, StandardCharsets.UTF_16LE),
                  MemorySegment.NULL,
                  MemorySegment.NULL,
                  SW_SHOW);
      if (result.address() <= 32) {
        throw new UncheckedIOException(
            new IOException(
                "ShellExecuteW failed with code " + result.address() + " for " + target));
      }
    } catch (final UncheckedIOException e) {
      throw e;
    } catch (final Throwable t) {
      throw new RuntimeException(t);
    }
  }

  /**
   * Reads a {@code LPWSTR} out-parameter WebView2 allocated, then frees it.
   *
   * @return the string, or {@code ""} when the call failed or produced no string
   */
  static String takeComString(int hr, MemorySegment str) {
    if (hr != 0 || str.address() == 0) {
      return "";
    }
    final var result = str.reinterpret(Long.MAX_VALUE).getString(0, StandardCharsets.UTF_16LE);
    coTaskMemFree(str);
    return result;
  }

  /**
   * Frees a COM-allocated memory block (e.g. a {@code LPWSTR} output from a WebView2 event
   * argument). Failures are ignored, this is best-effort cleanup.
   */
  static void coTaskMemFree(MemorySegment ptr) {
    try {
      CoTaskMemFree.invokeExact(ptr);
    } catch (final Throwable t) {
      /* best effort */
    }
  }

  /**
   * Resolves the function at vtable index {@code idx} of {@code comObj} and returns a {@link
   * MethodHandle} bound to the given {@link FunctionDescriptor}.
   */
  static MethodHandle resolve(MemorySegment comObj, int idx, FunctionDescriptor fd) {
    return Linker.nativeLinker().downcallHandle(vtableFn(comObj, idx), fd);
  }

  /** Drops an owned IUnknown reference. */
  static void release(MemorySegment comObj) {
    if (comObj.address() == 0) {
      return;
    }
    try {
      final var release = resolve(comObj, 2, FunctionDescriptor.of(JAVA_INT, ADDRESS));
      final var _ = (int) release.invokeExact(comObj);
    } catch (final Throwable ignored) {
      // Best effort during native resource cleanup.
    }
  }

  /**
   * Reads the function pointer at vtable slot {@code idx} of a COM object.
   *
   * <p>The first field of a COM object points at its vtable, an array of function pointers. This
   * follows that pointer and returns the address sitting at {@code idx}.
   */
  static MemorySegment vtableFn(MemorySegment comObj, int idx) {
    final var vtable =
        comObj
            .reinterpret(ADDRESS.byteSize())
            .get(ADDRESS, 0)
            .reinterpret((idx + 1) * ADDRESS.byteSize());
    return vtable.getAtIndex(ADDRESS, idx);
  }

  /**
   * Lays out a {@code GUID}: the first three groups are little-endian integers, and the last eight
   * bytes are stored as written.
   *
   * @param a the arena that owns the native allocations
   */
  static MemorySegment guid(Arena a, String text) {
    final var uuid = UUID.fromString(text);
    final var bytes = ByteBuffer.allocate(16);
    bytes.order(ByteOrder.LITTLE_ENDIAN);
    final var high = uuid.getMostSignificantBits();
    bytes.putInt((int) (high >>> 32));
    bytes.putShort((short) (high >>> 16));
    bytes.putShort((short) high);
    bytes.order(ByteOrder.BIG_ENDIAN);
    bytes.putLong(uuid.getLeastSignificantBits());
    return a.allocateFrom(JAVA_BYTE, bytes.array());
  }

  /** Not instantiable. */
  private Win32() {}
}
