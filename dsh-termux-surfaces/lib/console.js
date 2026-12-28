// The two faces that are not "run a command and read a pipe": a real console
// and a terminal that outlives the call.
//
// `pty` delegates to lib/pty_runner.py -- a pseudo-terminal is the only way a
// program that checks isatty will run at all, and Python's stdlib is the least
// fragile way to hold one open while answering prompts.
//
// `tmux` keeps the terminal, and therefore the program, after the call
// returns: the caller gets a captured screen, and the session can be named and
// returned to.

import { execFile, spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const PTY_RUNNER = fileURLToPath(new URL('./pty_runner.py', import.meta.url));

/**
 * Run a command under a pseudo-terminal.
 *
 * The command is given to a login shell inside the pty, which is what a person
 * would have done; `send` is typed once the program has settled, in order, and
 * a trailing newline is the Enter key.
 * @param options - command or explicit argv, cwd, env, sends, budget.
 * @returns the stripped transcript plus the exit code when the pty reports one.
 */
export async function runPty(options) {
  const {
    command,
    argv,
    cwd,
    env,
    send = [],
    settleMs = 3000,
    timeoutMs = 60_000,
    maxOutputChars = 20_000,
    python = '/usr/bin/python3',
  } = options;
  const config = {
    argv: argv ?? ['/usr/bin/bash', '-lc', command ?? ''],
    cwd: cwd ?? '',
    env: env ?? {},
    send,
    settleMs,
    timeoutMs,
    maxOutputChars,
  };
  const dir = mkdtempSync(join(tmpdir(), 'dss-pty-'));
  const file = join(dir, 'config.json');
  writeFileSync(file, JSON.stringify(config), 'utf8');
  try {
    const stdout = await new Promise((resolve, reject) => {
      execFile(python, [PTY_RUNNER, file], { timeout: timeoutMs + 10_000, maxBuffer: 8 * 1024 * 1024 }, (error, out) => {
        if (error && (out === '' || out === undefined)) {
          reject(error);
          return;
        }
        resolve(out);
      });
    });
    const parsed = JSON.parse(stdout);
    return { ...parsed, ok: true, error: undefined };
  } catch (error) {
    return {
      ok: false,
      output: '',
      exitCode: null,
      timedOut: false,
      durationMs: 0,
      truncated: false,
      error: `pty runner failed: ${error?.message ?? error}`,
    };
  } finally {
    try {
      rmSync(dir, { recursive: true, force: true });
    } catch {
      // a temp directory that outlives the call is not worth a failure
    }
  }
}

/** One tmux invocation, resolved with its stdout (never a throw). */
function tmux(args, env) {
  return new Promise((resolve) => {
    execFile('/usr/bin/tmux', args, { env, timeout: 15_000 }, (error, stdout, stderr) => {
      resolve({ ok: error === null, stdout: stdout ?? '', stderr: stderr ?? '', error });
    });
  });
}

/** A tmux session name that cannot collide with a person's own sessions. */
function sessionName(name) {
  const cleaned = String(name ?? '')
    .replace(/[^A-Za-z0-9_-]/g, '-')
    .slice(0, 40);
  return `dss-${cleaned === '' ? randomBytes(4).toString('hex') : cleaned}`;
}

/** True when that tmux session exists right now. */
export async function hasTerminal(name, env) {
  const listed = await tmux(['has-session', '-t', sessionName(name)], env);
  return listed.ok;
}

/**
 * Send a command into a tmux terminal, let it settle, capture the screen.
 *
 * With `keep` the session stays alive for the next call, which is the point:
 * a TUI keeps its state, a server keeps running, and the next call can answer
 * the prompt this one left on screen.
 * @param options - command, session name, sends, keep, budget.
 * @returns the captured screen; the exit code is unknown by design.
 */
export async function runTmux(options) {
  const {
    command,
    name,
    env = process.env,
    send = [],
    settleMs = 2500,
    keep = false,
    cwd,
  } = options;
  const target = sessionName(name);
  const started = Date.now();

  // The raw name: `hasTerminal` sanitises, and sanitising an already-sanitised
  // name would look for `dss-dss-<name>`.
  const exists = await hasTerminal(name, env);
  if (!exists) {
    const created = await tmux(
      ['new-session', '-d', '-s', target, '-x', '120', '-y', '40', '-c', cwd || process.env.HOME || '/'],
      env,
    );
    if (!created.ok) {
      return {
        ok: false,
        output: '',
        error: `could not start tmux: ${created.stderr.trim() || created.error?.message || 'unknown error'}`,
        exitCode: null,
        durationMs: Date.now() - started,
      };
    }
    // A pane that dies takes its output with it; keep it long enough to read.
    await tmux(['set-option', '-t', target, 'remain-on-exit', 'on'], env);
  }

  if (typeof command === 'string' && command !== '') {
    await tmux(['send-keys', '-t', target, '-l', command], env);
    await tmux(['send-keys', '-t', target, 'Enter'], env);
  }

  const wait = (ms) => new Promise((resolve) => setTimeout(resolve, ms));
  await wait(Math.max(200, settleMs));

  for (const entry of send) {
    const text = String(entry);
    const wantsEnter = text.endsWith('\n');
    await tmux(['send-keys', '-t', target, '-l', wantsEnter ? text.slice(0, -1) : text], env);
    if (wantsEnter) await tmux(['send-keys', '-t', target, 'Enter'], env);
    await wait(250);
  }

  if (send.length > 0) await wait(Math.max(200, settleMs));

  const captured = await tmux(['capture-pane', '-p', '-J', '-t', target, '-S', '-2000'], env);
  const output = captured.stdout.replace(/\n+$/, '\n');

  if (!keep) await tmux(['kill-session', '-t', target], env);

  return {
    ok: captured.ok,
    output,
    exitCode: null,
    durationMs: Date.now() - started,
    session: keep ? target : '',
    kept: keep,
    error: captured.ok ? undefined : captured.stderr.trim() || 'capture failed',
  };
}

/** Close one kept terminal, or all of this plugin's terminals. */
export async function closeTerminal(name, env, all = false) {
  if (all) {
    const listed = await tmux(['list-sessions', '-F', '#{session_name}'], env);
    const names = listed.stdout
      .split('\n')
      .map((line) => line.trim())
      .filter((line) => line.startsWith('dss-'));
    for (const entry of names) await tmux(['kill-session', '-t', entry], env);
    return names;
  }
  const target = sessionName(name);
  const result = await tmux(['kill-session', '-t', target], env);
  return result.ok ? [target] : [];
}

/** The kept terminals right now, for the surfaces report. */
export async function listTerminals(env) {
  const listed = await tmux(['list-sessions', '-F', '#{session_name}\t#{session_created}'], env);
  if (!listed.ok) return [];
  return listed.stdout
    .split('\n')
    .map((line) => line.trim())
    .filter((line) => line.startsWith('dss-'))
    .map((line) => {
      const [name] = line.split('\t');
      return { name, created: Number(line.split('\t')[1] ?? 0) * 1000 || null };
    });
}

export { spawn };
