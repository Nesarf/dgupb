# Changelog

## v0.17.0 - 2026-12-28

- Add `dsh-termux-surfaces`: DSH tool plugin exposing the Debian-in-Termux execution surfaces
  (Debian shells/interpreters, Termux, Android, real pty and tmux terminals) as `shell_surfaces`.
- Add `recorder/`: the リーリア Android screen recorder built with the dgupb devkit toolchain
  (aapt2 + d8 + apksigner, optional `devkit/ffbuild` H.264 library); build output and keystore ignored.
- Add `tools/`: host helper scripts `start-services.sh` (Tor + VtuberMonitorLink) and `webgrab.mjs`
  (headless Chromium page grabber), plus usage notes.
- Add `devkit/android-harness-notes.md`: Android WebView + native core harness lessons from MAS Go.
- Ignore `*.bak-*` and recorder build artifacts.

## v0.16.0 - 2026-12-28

- Update every legacy `local-*` plugin's `engines.dsh` to accept the current `0.3.0-alpha.1 – <0.4.0-0` line, so DSH Go 0.3.0-rc.2 no longer denies them on profile startup.
- `local-sweeper`: use the supported `puzzle` icon instead of the unknown `grid`.
- Bring the previously host-installed `local-a-toolbox` (toolbox panel) into dgupb with the same DSH Go 0.3 compatibility range.
- All plugins pass `dsh-go-plugin` checker `--load` with two host-side handlers available.

## v0.15.0 - 2026-12-28

- New `local-office`: rewrite MAS Go's built-in `office_read` capability as a DSH Go native plugin. Pick a Word / Excel / PPT / PDF / HTML / TXT file with the system picker, let the host's LibreOffice extract text into the panel, then copy it. Temp files are per-selection and removed after extraction.

## v0.14.0 - 2026-12-28

- New `local-mas`: a DSH Go native panel for MAS Go, showing mood, bond, skills, memories, plan, chat count, API/development-server status, with start-server and copy-LAN-URL actions. The project path can be overridden with `MAS_GO_APP_DIR`.

## v0.13.0 - 2026-11-26

- `devkit/ffbuild` can now ship ffmpeg inside an Android app. Four things had to be
  right or the result simply would not `dlopen`: a `DT_SONAME` (manual links have
  none), `libc.so` actually listed in NEEDED (Zig's `-lc` gets dropped by
  `--as-needed`, after which `stdout` and `longjmp` cannot resolve), every static
  library built with `-fPIC` (aarch64 `adrp/add` relocations otherwise fail), and
  `-Bsymbolic` to stop ffmpeg's internal tables from being preempted.
- New `build-x264.sh` and `link-shared.sh`. The CLI is compiled as a library
  (`main` renamed to `ffmpeg_main`) because Android refuses to execute binaries
  from app data, then wrapped by `jni_glue.c`, which also supplies `stdout` /
  `stderr` since bionic keeps them inside its private `__sF` array.
- Targeting is tighter now: only what a recorder needs, plus libx264 for real
  H.264 software encoding instead of the built-in mpeg4 fallback.

## v0.12.0 - 2026-11-25

- New `devkit/android-cc`: a toolchain that runs natively on an aarch64 device
  and still emits Android native libraries. The NDK's clang is x86_64-only and
  qemu needs an amd64 glibc the device does not have, so this pairs Zig (native
  aarch64, knows the Android ABI) with the NDK's sysroot, which is pure data.
- New `devkit/ffbuild`: targeted ffmpeg builds using that toolchain, with
  `fix-config.py` correcting the platform macros cross detection gets wrong and
  the link line stripped of dxgi/d3d11/d3d12/atomic stubs that only exist as
  Windows placeholders in the sysroot.

## v0.11.0 - 2026-11-25

- Drop the surface around `devkit`. The C bridge, the web console and the
  `local-devkit` panel are gone: the only consumer of these tools is the agent
  that already has a shell, so an HTTP hop and a UI were pure overhead. What is
  left is `devkit/bin/apkbuild` and `devkit/bin/newproj`, headless scripts you
  call and forget. `devkit/README.md` records why.

## v0.10.0 - 2026-11-25

- New `devkit/`: a local toolchain for dsh-go with C and Java at the core.
  `bin/devkit-bridge` is a C HTTP bridge bound to 127.0.0.1 with a command
  whitelist (no shell chaining) that any client on the phone can call;
  `bin/apkbuild` turns a plain Java Android project into a signed APK through
  aapt2 + d8 + apksigner with no Gradle and no Android Studio; `bin/devkit-run`
  starts, stops and reports on the bridge; `bin/newproj` scaffolds a project with a
  generated keystore that apkbuild compiles as-is. Build the binary with `make -C devkit`.
- New `local-devkit` plugin: panel showing bridge state, port, pid and whether
  aapt2 / d8 / apksigner / android.jar are ready, with start / stop actions.

## v0.9.0 - 2026-11-21

- `local-sweeper`: new plugin. Minesweeper panel with an ASCII board and shape-hint stats;
  playable desktop builds (Swing / tkinter) and the generator live in `local-sweeper/src/`.

## v0.8.0 - 2026-11-16

- `local-asc`: add VML LLM settings block (provider/model/key state, set key from clipboard,
  test connection) so the monitor's LLM can be configured from dsh-go.

## v0.7.0 - 2026-11-16

- Merge VML (Vtuber's Monitor Link) service control into `local-asc`: start/stop the local
  monitor service and show its state next to the Aragami audit.

## v0.6.0 - 2026-11-16

- Add `local-lineweight`: LineWeight panel for weighted vector linework and `--fit` measurement.

## v0.5.0 - 2026-11-16

- Add `local-ichiwatashi`: pixel-art measurement panel calling Ichiwatashi's judge.
- Add `local-volcano`: host observer panel (processes, load, memory, disk).

## v0.4.0 - 2026-11-16

- Add `local-asc`: Aragami-SilentCrystal panel for Tor Browser / Firefox static posture audit.

## v0.3.0 - 2026-11-16

- Add `local-mega`: Mim index panel for mega-index-map Library statistics.
- Add `local-shell`: host environment panel (memory, load, disk, node).

## v0.2.0 - 2026-11-16

- Add `local-snippets`: quick text snippet panel with user template file.
- Add `local-phone-status`: battery, temperature, Wi-Fi and storage panel via Termux:API.
- Add `local-code-point`: turn clipboard text into Unicode code points.
- Add per-plugin README files.
- Add MIT LICENSE, .gitignore, install.sh, CHANGELOG and GitHub workflows.

## v0.1.0 - 2026-11-16

- Add `local-dsh-ime`: character table, code point convert, clipboard paste panel.
- Add `local-termux-tools`: Termux bridge status, clipboard, notification panel.
- Add `local-trime-console`: read-only Rime/Trime config status panel.
- Add project icon and README.
