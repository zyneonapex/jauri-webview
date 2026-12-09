# Window Lab

The window features of Jauri Webview in one window, to try them by hand:

- **System theme**: `onThemeChanged` and the `data-system-theme` attribute. The window is built with
  `followSystemTheme(true)`, so the title bar turns dark and light with the system.
- **Title bar colors and corners**: `TitleBar` and `CornerStyle`, Windows 11 only. The buttons are disabled where the
  system cannot do it.
- **Remember the window**: `rememberWindow("window-lab")`. Resize, move or maximize the window, close it and start it
  again. The page shows the file the state is saved in.
- **File dialogs**: `openFile`, `openFiles`, `saveFile` and `pickFolder` with a file filter.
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
