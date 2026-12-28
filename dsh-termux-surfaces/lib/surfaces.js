// The surface table for a Debian-in-Termux machine.
//
// This machine has three concentric userlands, and they are not the same thing:
//
//   * `debian`  -- the PRoot Debian rootfs the harness itself runs in: apt,
//                  glibc, /usr/bin. The default world for ordinary work.
//   * `termux`  -- the Android-side Termux installation, reached through its
//                  own binaries. Same device, different libc, different PATH:
//                  clang, php, ruby, lua, the Android SDK, and Termux's own
//                  package tree live there and nowhere else.
//   * `android` -- /system/bin: the host's getprop, cmd, input, logcat. Not
//                  Linux, not Termux; the phone itself.
//
// A face is one addressable way to run a command inside one of those worlds.
// `exe` is resolved lazily so a path fixed after import still applies.

import { accessSync, constants, existsSync } from 'node:fs';
import { join } from 'node:path';

/** Where the Termux installation lives, unless the machine moved it. */
const TERMUX_PREFIX = process.env.DSH_TERMUX_PREFIX ?? '/data/data/com.termux/files/usr';

/** Termux' own HOME. Not the Debian root: a program run there should see its own. */
const TERMUX_HOME = process.env.DSH_TERMUX_HOME ?? '/data/data/com.termux/files/home';

/** The host's executable directories, in the order Android gives them. */
const ANDROID_PATH = process.env.DSH_ANDROID_PATH ?? '/system/bin:/system/xbin:/system_ext/bin';

/**
 * The environment a face runs with.
 *
 * `debian` inherits: it is the world the harness already lives in, and a
 * scrubbed environment there would break PATH lookups the caller expects.
 * `termux` and `android` are foreign worlds, so their PATH and HOME are set
 * rather than inherited -- inheriting the Debian PATH is exactly the mistake
 * that makes `termux` find glibc binaries it cannot load.
 */
function envFor(world) {
  const base = { ...process.env };
  if (world === 'termux') {
    return {
      ...base,
      HOME: TERMUX_HOME,
      PREFIX: TERMUX_PREFIX,
      TMPDIR: join(TERMUX_PREFIX, 'tmp'),
      PATH: `${join(TERMUX_PREFIX, 'bin')}:/system/bin`,
      LD_LIBRARY_PATH: join(TERMUX_PREFIX, 'lib'),
    };
  }
  if (world === 'android') {
    return { ...base, PATH: ANDROID_PATH, HOME: '/' };
  }
  return base;
}

/** True when `path` is executable, which is what "this face exists" means. */
function executable(path) {
  if (path === '' || !existsSync(path)) return false;
  try {
    accessSync(path, constants.X_OK);
    return true;
  } catch {
    return false;
  }
}

/**
 * The table, keyed by the value the tool's `surface` argument accepts.
 * @returns the specs, present or not; `resolveSurfaces` decides presence.
 */
export function surfaceSpecs() {
  const debian = (name) => `/usr/bin/${name}`;
  const termux = (name) => join(TERMUX_PREFIX, 'bin', name);

  const specs = {
    // ---- Debian: the world the harness runs in -------------------------
    bash: {
      world: 'debian',
      kind: 'shell',
      exe: debian('bash'),
      argv: (command) => ['-c', command],
      session: { args: ['-s'] },
      versionText: 'printf %s "$BASH_VERSION"',
      summary: 'GNU bash 5 in the Debian rootfs: arrays, [[ ]], process substitution',
      guide:
        'The default face for ordinary shell work: POSIX plus the bash-isms that are fine here. ' +
        'Use `dash` when the question is whether a script is POSIX-clean, and a session when state ' +
        '(cd, exported variables) has to survive between calls.',
      capabilities: { posix: true, session: true, interactive: false },
    },
    dash: {
      world: 'debian',
      kind: 'shell',
      exe: debian('dash'),
      argv: (command) => ['-c', command],
      session: { args: ['-s'] },
      versionText: 'dpkg-query -W -f="${Version}" dash 2>/dev/null || printf unknown',
      summary: 'dash, Debian\'s /bin/sh: strict POSIX, where a bash-ism fails loudly',
      guide:
        'Use when the question is whether a script is POSIX-clean: dash refuses `[[`, `local` outside a ' +
        'function, `source`, and arrays, so a failure here is information rather than a nuisance.',
      capabilities: { posix: true, session: true, interactive: false },
    },
    zsh: {
      world: 'debian',
      kind: 'shell',
      exe: debian('zsh'),
      argv: (command) => ['-c', command],
      session: { args: ['-s'] },
      versionText: 'printf %s "$ZSH_VERSION"',
      summary: 'zsh 5.9: glob qualifiers, parameter expansion flags, associative arrays',
      guide:
        'Use when the job is zsh itself -- glob qualifiers, `${(f)var}`, `setopt`, associative arrays -- ' +
        'or when a script is written for zsh and would be mangled by bash.',
      capabilities: { posix: false, session: true, interactive: false },
    },
    fish: {
      world: 'debian',
      kind: 'shell',
      exe: debian('fish'),
      argv: (command) => ['-c', command],
      versionText: 'printf %s "$version"',
      summary: 'fish 4: a non-POSIX shell with its own syntax and structured variables',
      guide:
        'Use when the task is fish itself. Its syntax is not POSIX: `set -l x 1`, `math`, `count`, and ' +
        'no `$(...)`. A POSIX job belongs on `bash` or `dash`. No persistent session: fish reads a piped ' +
        'stdin as a script file and waits for EOF.',
      capabilities: { posix: false, session: false, interactive: false },
    },
    tcsh: {
      world: 'debian',
      kind: 'shell',
      exe: debian('tcsh'),
      argv: (command) => ['-c', command],
      session: { args: ['-s'], marker: (nonce) => `echo "__DSS_${nonce}__$status"` },
      versionText: 'printf %s "$version"',
      summary: 'tcsh 6.24: the C-shell, for csh scripts and history-style syntax',
      guide:
        'Use when the job is a csh/tcsh script. Variables are `set x = 1`, conditionals are `if ( ... ) then`, ' +
        'and the exit status variable is `$status`, not `$?`.',
      capabilities: { posix: false, session: true, interactive: false },
    },
    mksh: {
      world: 'debian',
      kind: 'shell',
      exe: debian('mksh'),
      argv: (command) => ['-c', command],
      session: { args: ['-s'] },
      versionText: 'printf %s "$KSH_VERSION"',
      summary: 'mksh R59: the MirBSD Korn shell, POSIX with ksh additions',
      guide:
        'Use when a script targets ksh (mksh) rather than bash: `print`, `${.sh.version}`, integer ' +
        'arithmetic without `(( ))` on some builds.',
      capabilities: { posix: true, session: true, interactive: false },
    },
    ksh: {
      world: 'debian',
      kind: 'shell',
      exe: debian('ksh'),
      argv: (command) => ['-c', command],
      session: { args: ['-s'] },
      versionText: 'printf %s "${.sh.version}"',
      summary: 'AT&T ksh93u+m: the reference Korn shell, with compound variables',
      guide:
        'Use when the job is ksh93 specifically: compound variables, `typeset -T`, disciplines. ' +
        '`dash` is the stricter POSIX check; `mksh` is the smaller ksh.',
      capabilities: { posix: true, session: true, interactive: false },
    },
    busybox: {
      world: 'debian',
      kind: 'shell',
      exe: debian('busybox'),
      argv: (command) => ['sh', '-c', command],
      session: { args: ['sh', '-s'] },
      versionText: 'busybox 2>&1 | head -1',
      summary: 'BusyBox 1.37 ash + its ~400 applets: the small userland, not bash',
      guide:
        'Use when a script must run under BusyBox (routers, Alpine-style images) or when the point is ' +
        'a tool the applet set provides (`busybox wget`, `busybox httpd`).',
      capabilities: { posix: true, session: true, interactive: false },
    },

    // ---- Debian interpreters -------------------------------------------
    python: {
      world: 'debian',
      kind: 'interpreter',
      exe: debian('python3'),
      argv: (command) => ['-c', command],
      versionText: 'import sys; print(sys.version.split()[0])',
      summary: 'Debian python3 (3.13): the rootfs interpreter, with apt-installed modules',
      guide:
        'Use for a Python job that belongs to the Debian world: `apt install python3-*` modules, ' +
        'Debian paths, file APIs. The command is Python source, not a shell line.',
      capabilities: { posix: false, session: false, interactive: false },
    },
    perl: {
      world: 'debian',
      kind: 'interpreter',
      exe: debian('perl'),
      argv: (command) => ['-e', command],
      versionText: 'print $^V',
      summary: 'Debian perl 5.40: one-liners and regex work',
      guide: 'Use for a perl one-liner or a regex job. The command is perl source, not a shell line.',
      capabilities: { posix: false, session: false, interactive: false },
    },
    node: {
      world: 'debian',
      kind: 'interpreter',
      exe: debian('node'),
      argv: (command) => ['-e', command],
      versionText: 'console.log(process.version)',
      summary: 'Debian Node.js 22 (the harness runtime)',
      guide:
        'Use for a small JavaScript job with the same runtime the harness uses. The command is ' +
        'JavaScript source, not a shell line.',
      capabilities: { posix: false, session: false, interactive: false },
    },

    // ---- Termux: the Android-side userland -----------------------------
    termux: {
      world: 'termux',
      kind: 'userland',
      exe: termux('bash'),
      argv: (command) => ['-c', command],
      session: { args: ['-s'] },
      versionText: 'printf %s "${BASH_VERSION}-termux"',
      summary: 'Termux bash + the Android userland: clang, php, ruby, lua, the Android SDK',
      guide:
        'Use when the job needs something only the Termux side has: the Android SDK/NDK, termux packages ' +
        '(`pkg install ...`), bionic-linked binaries, Termux storage paths (/sdcard), or the `$PREFIX` tree. ' +
        'Commands run with Termux\'s own PATH and HOME, so `python`, `clang`, `php` there are the Termux ' +
        'ones -- not the Debian ones. Build tools that emit Android binaries belong here.',
      capabilities: { posix: true, session: true, interactive: false },
    },

    // ---- Android host ---------------------------------------------------
    android: {
      world: 'android',
      kind: 'host',
      exe: '/system/bin/sh',
      argv: (command) => ['-c', command],
      versionText: 'getprop ro.build.version.release',
      summary: 'the Android host itself: getprop, cmd, input, logcat, am, pm, dumpsys',
      guide:
        'Use when the question is about the device rather than Linux: model and Android version ' +
        '(`getprop`), services (`cmd -l`), packages (`pm list packages`), UI (`input tap`), logs ' +
        '(`logcat -d`). This is /system/bin, not bash: no pipes into glibc tools, but POSIX sh works.',
      capabilities: { posix: false, session: false, interactive: false },
    },

    // ---- Consoles and terminals ----------------------------------------
    pty: {
      world: 'debian',
      kind: 'console',
      exe: debian('python3'),
      argv: () => [],
      summary: 'a real pseudo-terminal: prompts, TUI programs, anything that checks isatty',
      guide:
        'Use when a program refuses a pipe: `apt install` waiting for a yes/no, `ssh` asking for a ' +
        'password (which this cannot answer safely), `top`, `vim`, a REPL. Pass `send` to type answers ' +
        'after the program has settled; the transcript comes back with escape sequences stripped.',
      capabilities: { posix: false, session: false, interactive: true },
    },
    tmux: {
      world: 'debian',
      kind: 'terminal',
      exe: debian('tmux'),
      argv: () => [],
      summary: 'a detached tmux terminal that outlives the call, with a captured screen',
      guide:
        'Use when the job is a terminal rather than a command: a TUI that has to be looked at after it ' +
        'settles, a program that keeps running after the call returns, or a prompt answered in stages. ' +
        'Pass `terminal_session` to reuse one named session across calls; the screen is captured as text.',
      capabilities: { posix: false, session: true, interactive: true },
    },
  };

  return specs;
}

/**
 * The specs with presence decided.
 *
 * A face is present when its executable is: a path is what a caller can check
 * and what an absent report should name. World membership is not a substitute --
 * `termux` is only present if the Termux tree exists, which is the fact that
 * matters on a machine that is not a phone.
 * @returns a map id -> spec, each carrying `present` and, when absent, `absent`.
 */
export function resolveSurfaces() {
  const resolved = {};
  for (const [id, spec] of Object.entries(surfaceSpecs())) {
    const present = executable(spec.exe);
    resolved[id] = {
      ...spec,
      present,
      absent: present ? '' : `looked for an executable at ${spec.exe}`,
    };
  }
  return resolved;
}

/** The ids that are actually usable on this machine. */
export function presentIds() {
  return Object.entries(resolveSurfaces())
    .filter(([, spec]) => spec.present)
    .map(([id]) => id);
}

/** The environment a face runs with, exported for the runner and the tests. */
export { envFor, executable, TERMUX_PREFIX, TERMUX_HOME, ANDROID_PATH };
