# Backdrop Lab

Shows the system materials of Jauri Webview (Mica, Mica Alt and Acrylic on Windows 11, the vibrancy
materials of macOS) and which of them the current system draws. Pick one on the left, the window changes at
once.

```java
Webview webview = Webview.builder()
    .backdrop(Backdrop.AUTO)  // best material of the platform, a plain window elsewhere
    .html(page)
    .build();

// or choose per platform, the first the system supports wins
Webview.builder().backdrop(Backdrop.MICA_ALT, Backdrop.MICA, Backdrop.WINDOW_BACKGROUND);

webview.setBackdrop(Backdrop.ACRYLIC); // at runtime, from any thread
```

The page makes `html` and `body` transparent only while a material is shown, with the attribute the library
puts on `<html>`:

```css
html[data-backdrop] body { background: transparent; }
html:not([data-backdrop]) body { background: Canvas; }
```

Run it from the repository root after `mvn package`:

```
java --enable-native-access=ALL-UNNAMED -cp jauri-webview/target/classes examples/backdrop/src/main/java/BackdropExample.java
```

macOS also needs `-XstartOnFirstThread`.
