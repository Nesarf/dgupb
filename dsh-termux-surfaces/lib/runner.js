// Running one command on one surface.
//
// Everything here is boring on purpose: spawn the exact argv the table built,
// drain both pipes with a cap, enforce a budget that is reported as a timeout
// rather than dressed up as a failure, and hand back UTF-8 text.

import { spawn } from 'node:child_process';

/** A command that never returns must not hold the caller forever. */
const DEFAULT_TIMEOUT_MS = 120_000;

/** How much of a stream is kept before the rest is counted and dropped. */
const DEFAULT_MAX_OUTPUT_CHARS = 20_000;

/**
 * Build the exact argv for a face.
 *
 * The command travels as ONE argument on every shell and interpreter face, so
 * a caller's quoting is never re-parsed by a second layer. `pty` and `tmux`
 * are the exceptions: they take a program to type into a terminal, and the
 * console module owns their shape.
 * @param spec - the resolved surface spec.
 * @param command - the command text.
 * @returns the argv, program first.
 */
export function buildArgv(spec, command) {
  return [spec.exe, ...spec.argv(command)];
}

/**
 * Run a face to completion and collect its output.
 *
 * On timeout the process gets SIGTERM, then SIGKILL after a grace period: a
 * shell that ignores the first signal must not leave a job behind. The result
 * says `timedOut` and still carries whatever arrived before the budget expired,
 * which is usually the useful part.
 * @param options - exe, argv, env, cwd, timeout and output cap.
 * @returns a settled result; a spawn failure comes back as `error`, not a throw.
 */
export function runOnce(options) {
  const {
    argv,
    env,
    cwd,
    timeoutMs = DEFAULT_TIMEOUT_MS,
    maxOutputChars = DEFAULT_MAX_OUTPUT_CHARS,
    stdin,
  } = options;
  const started = Date.now();
  return new Promise((resolve) => {
    let child;
    try {
      child = spawn(argv[0], argv.slice(1), {
        env,
        cwd: cwd || undefined,
        stdio: ['pipe', 'pipe', 'pipe'],
      });
    } catch (error) {
      resolve({
        ok: false,
        error: `could not start ${argv[0]}: ${error?.message ?? error}`,
        stdout: '',
        stderr: '',
        exitCode: null,
        signal: null,
        timedOut: false,
        truncated: false,
        durationMs: Date.now() - started,
      });
      return;
    }

    let stdout = '';
    let stderr = '';
    let dropped = 0;
    let timedOut = false;
    let settled = false;

    const keep = (existing, text) => {
      if (existing.length >= maxOutputChars) {
        dropped += text.length;
        return existing;
      }
      const room = maxOutputChars - existing.length;
      if (text.length > room) {
        dropped += text.length - room;
        return existing + text.slice(0, room);
      }
      return existing + text;
    };

    child.stdout?.on('data', (chunk) => {
      stdout = keep(stdout, chunk.toString('utf8'));
    });
    child.stderr?.on('data', (chunk) => {
      stderr = keep(stderr, chunk.toString('utf8'));
    });

    if (stdin !== undefined && child.stdin) {
      child.stdin.end(stdin);
    } else {
      child.stdin?.end();
    }

    const killTimer = setTimeout(() => {
      timedOut = true;
      child.kill('SIGTERM');
      setTimeout(() => child.kill('SIGKILL'), 2000).unref?.();
    }, timeoutMs);
    killTimer.unref?.();

    const settle = (exitCode, signal, error) => {
      if (settled) return;
      settled = true;
      clearTimeout(killTimer);
      resolve({
        ok: error === undefined && !timedOut && exitCode === 0,
        error: error?.message,
        stdout,
        stderr,
        exitCode,
        signal,
        timedOut,
        truncated: dropped > 0,
        droppedChars: dropped,
        durationMs: Date.now() - started,
      });
    };

    child.on('error', (error) => settle(null, null, error));
    child.on('close', (code, signal) => settle(code, signal));
  });
}

export { DEFAULT_TIMEOUT_MS, DEFAULT_MAX_OUTPUT_CHARS };
