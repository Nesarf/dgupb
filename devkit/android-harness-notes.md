# Android harness engineering notes

From building an Android WebView + native-core LLM client (MAS Go), the reusable engineering
patterns for future Android harness apps are:

- **Bundled frontend + native core in one APK.** Put a Vite/React SPA in `assets/www`, serve it
  through a custom `WebViewClient` for an internal host (e.g. `mas.local`), and ship the native
  core as an uncompressed `lib/arm64-v8a/*.so` extracted from app assets. Keep the web bundle free
  of API keys; load secrets from app-private storage.
- **Streaming local media with Range.** When a WebView plays user-selected files, serve them through
  `shouldInterceptRequest` with `Accept-Ranges`/`Content-Range` and 206 responses. Persist SAF tree
  grants with `takePersistableUriPermission(uri, FLAG_GRANT_READ_URI_PERMISSION)` only (extra
  permission flags can make the call fail silently), and index by URI rather than copying large files.
- **Resilient JS bridge.** For async native work (folder scan, picker, file import), return through a
  named window callback and always call it on cancel/failure too, otherwise the web UI can stick in a
  busy state. Wrap callbacks in try/catch and marshal to the UI thread.
- **No-Gradle APK builds.** `devkit/bin/apkbuild` (aapt2 + javac + d8 + apksigner) is enough for
  shell-style harness apps; keep signing keys and build output ignored. `devkit/ffbuild` shows how to
  ship native libs that `dlopen` on Android (SONAME, `-fPIC`, `-Bsymbolic`, explicit `libc.so`).
- **State and metadata.** Use SQLite or localStorage snapshots with explicit schema versions; keep
  media metadata indexing incremental (file name + size + parser version) so rescans are cheap.
- **Layout and motion.** Test at 360 px and 390 px widths; keep controls in a flex column with a
  wrapping toolbar, avoid fixed-width info columns beside buttons, and respect safe-area insets.
- **Licensing.** Bundle project/upstream/third-party license texts into the APK assets and keep a
  single release script that regenerates assets, embeds license files, builds, signs, and copies
  versioned APKs.
