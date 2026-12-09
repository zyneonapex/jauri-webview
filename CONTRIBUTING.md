# Contributing to jauri-webview

Thank you for wanting to help. This page explains what the project is, how it is built, and the rules we work by, so
that your first pull request goes smoothly. If something here is unclear or outdated, that is a bug in this file: open
an issue or fix it.

## What the project is

Jauri Webview is a small Java 25 library that puts the native webview of the platform into a window:

| Platform | Engine | How it is reached |
|----------|--------|-------------------|
| Windows | WebView2 (Edge) | Win32 and COM through the Foreign Function & Memory API |
| Linux | WebKitGTK 6 with GTK 4 | GTK, GLib and WebKit through FFM |
| macOS | WKWebView | the Objective-C runtime through FFM |

There is no JNI, no JNA and no bundled native binary, and apart from the JSpecify annotations no dependency. The
library is a fork of [avaje-webview](https://github.com/avaje/avaje-webview), is developed for the NEX App, and is
published under the Maven coordinates `com.zyneonstudios.apex:jauri-webview`. The Java package and the module are still
called `io.avaje.webview`, on purpose: switching from upstream is a change of the dependency only. Please do not rename
packages.

## Repository layout

```
jauri-webview/                 the library
  src/main/java/io/avaje/webview/
    Webview.java               the public API: interface, nested Builder
    WebviewBuilder.java        builds a window for the current platform
    WebviewBase.java           everything that is the same on all platforms
    windows/  linux/  macos/   one native implementation each
  src/main/resources/META-INF/native-image/   GraalVM reachability metadata
  src/test/java/               tests, see "Tests" below
examples/                      runnable apps (backdrop, window-lab, hello-world, ...)
docs/                          generated JavaDoc, do not edit by hand
README.md                      user documentation
```

Features go through three layers, and a change usually touches all of them:

1. **`Webview` / `Webview.Builder`** describe the feature for users, with JavaDoc.
2. **`WebviewBase`** holds the shared logic and declares protected `...Impl` methods.
3. **`Win32WebView`, `GtkWebView`, `CocoaWebView`** implement the `...Impl` methods. A platform that cannot do
   something does nothing and does not throw, and the JavaDoc says so.

## Requirements

- **JDK 25** (we use GraalVM 25, plain OpenJDK 25 works for everything except native image).
- **Maven**, there is no wrapper in the repository.
- To run the windows: Windows 10/11 with the WebView2 runtime, Linux with GTK 4 and WebKitGTK 6
  (`libgtk-4-1`, `libwebkitgtk-6.0-4`), or macOS. On a headless Linux machine use `xvfb-run` or a Wayland compositor
  such as weston.

## Building and testing

```sh
mvn clean package      # compile, test, build the JavaDoc into docs/
mvn clean verify       # what CI runs (on Linux under xvfb)
mvn -pl jauri-webview test -Dtest=BackdropTest     # one test class
```

The tests open **real windows**. That has consequences:

- A test must close its window. A test that waits for a page that never loads will hang the build, and
  `@Timeout` cannot interrupt a native message loop. Close from `onPageLoaded` or with a timer, and give every test an
  upper bound.
- A test must **never open a modal system dialog** (file chooser, message box) on Windows or macOS, because nobody is
  there to answer it and `package` would hang. Such tests are limited with `@EnabledOnOs(OS.LINUX)`, where the dialog is
  not modal.
- Tests must not leave files behind. WebView2 keeps its data folder locked for a moment after a window closed, so do not
  use `@TempDir` for a `dataDirectory`; clean up best-effort when the JVM ends.
- Skipping or deleting a failing test is not a fix. Find out why it fails.

CI only runs on Linux. Please run the tests on your own platform before you open a pull request and say in the
description what you could and could not try.

## Rules for changes

**Behaviour**
- A new feature has an **off by default** setting when it changes how existing windows look or behave. Opt in with a
  builder method, and make it switchable at runtime where that makes sense.
- Platform differences are documented in the JavaDoc: what happens on the other platforms (usually "nothing").
- Anything that reaches native code must not throw into native code. An exception that escapes an upcall terminates the
  JVM. Catch, log through `System.Logger`, and carry on.
- Calls from other threads go through `dispatch`. Touching a window from the wrong thread is a bug on every platform.
- Never block the UI thread with a callback you do not own. Slow work belongs in `bindAsync`.

**Code**
- Java 25, 2-space indent, UTF-8, LF line endings, no trailing whitespace (see `.editorconfig`).
- Nullability is declared with JSpecify (`@Nullable`), not with other annotation libraries.
- No new runtime dependencies.
- Every public type and method has JavaDoc, written for the person who uses the API. The JavaDoc is part of the
  deliverable, a pull request without it is not done.
- Comments explain *why*. Do not narrate what the next line does.

**Native image**
- FFM calls are listed in `META-INF/native-image/.../reachability-metadata.json`. A new downcall or upcall signature
  needs an entry, or the native image build breaks at run time and not at compile time.
- The metadata can be collected by running the tests with the GraalVM `native-image-agent`. The surefire `argLine` in
  `jauri-webview/pom.xml` is fixed, so pass the agent through `JAVA_TOOL_OPTIONS`. Calls that no test reaches (the file
  dialogs on Windows, for example) have to be added by hand.

**Documentation**
- `README.md` documents released behaviour for users and **names the released version** in its examples. Do not bump the
  version in the README in a feature pull request; that happens with the release.
- `docs/` is generated by `mvn package`. Never edit it by hand, and do not review it line by line; look at the source
  JavaDoc instead.
- Add a short section and a code sample to the README for every user-visible feature, and an example to `examples/` if
  the feature has something to look at.

**Versions**
- `main` carries the next version in all `pom.xml` files (root, `jauri-webview`, `examples/*`) so that a snapshot build
  never clashes with a released one. A release bumps the README to match.

## Pull requests

1. For anything bigger than a bug fix, open an issue or a draft pull request first, so the API can be agreed on before
   it is written.
2. Keep a pull request to one subject. A refactoring and a feature are two pull requests.
3. Describe what changed, why, and **what you tested on which platform**. "Not tried on macOS" is a perfectly good
   sentence.
4. Be ready for questions about the other two platforms. We would rather ship a feature as Windows-only and say so than
   ship something that has never been run.
5. Write commit messages that say what changed and why.

## Reporting a bug

Please include the operating system and its build number, the Java version, the engine version (WebView2 runtime or
WebKitGTK), a minimal piece of code that shows the problem, and the log output. For a window that does not close or a
freeze, a thread dump (`jstack <pid>`) is worth more than any description.

## License

By contributing you agree that your contribution is released under the [MIT License](LICENSE) of the project.
