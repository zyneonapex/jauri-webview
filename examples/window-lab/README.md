# Window Lab

The window features of Jauri Webview in one window, to try them by hand:

- **System theme**: `onThemeChanged` and the `data-system-theme` attribute. The window is built with
  `followSystemTheme(true)`, so the title bar turns dark and light with the system.
- **Title bar colors and corners**: `TitleBar` and `CornerStyle`, Windows 11 only. The buttons are disabled where the
  system cannot do it.
- **Remember the window**: `rememberWindow("window-lab")`. Resize, move or maximize the window, close it and start it
  again. The page shows the file the state is saved in.
- **File dialogs**: `openFile`, `openFiles`, `saveFile` and `pickFolder` with a file filter.
- **Drag test** (three buttons): borderless window to compare `STRICT`, `INHERIT` and `INHERIT_EXCEPT_CONTROLS`.
- **Background color**: windows with `backgroundColor`, plain, borderless and with the app scheme.
- **Events**: buttons that maximize, restore, minimize and go full screen, a drop zone and a page that does not
  exist. The log shows what `onWindowState`, `onMaximized`/`onUnmaximized`, `onFileDrop`, `onLoadFailed` and
  `onCrashed` report.
- **Page tools, position, downloads**: one button per call: `reload`, `setZoom`, `findInPage`/`clearFind`, `print`,
  `setContextMenuEnabled`, `getPosition`/`setPosition`/`center`, `setAlwaysOnTop`, `setResizable` and `clearSiteData`.
  The download link goes through `onDownload`, which saves the file to `~/Downloads/jauri-lab`.
- **Permissions**: choose what `onPermission` answers (`DEFAULT`, `ALLOW`, `DENY`) and open the permission test. It
  runs on the app scheme, because camera, microphone and the rest only exist on a secure page, and uses a fresh
  profile each time. It asks for camera, microphone, location, notifications and clipboard reading.
- **Custom title bar**: opens a borderless window with `data-webview-drag`, `data-webview-no-drag` and the buttons of
  `window.jauri.window`.

```java
Webview webview = Webview.builder()
    .followSystemTheme(true)
    .rememberWindow("window-lab")
    .titleBar(TitleBar.of(0x1E1E2E, 0xCDD6F4))
    .cornerStyle(CornerStyle.ROUND_SMALL)
    .html(page)
    .build();

webview.openFile("Open a file", FileFilter.of("Text files", "txt", "md"))
    .thenAccept(file -> file.ifPresent(System.out::println));
```

Run it from the repository root after `mvn package`:

```
java --enable-native-access=ALL-UNNAMED -cp jauri-webview/target/classes examples/window-lab/src/main/java/WindowLabExample.java
```

On macOS add `-XstartOnFirstThread`.
