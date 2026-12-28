// Persistent shells.
//
// A session is one long-lived shell per (owner, surface, name) with its stdin
// and stdout held open, so `cd` and exported variables survive between calls.
// It is a process with a pipe, not a terminal: a random nonce line marks where
// one command's output ends, which is the one signal every shell here prints
// without a prompt.
//
// Three things close a session: the sweep before each call (thirty minutes of
// idle by default), the plugin being unloaded, and a command that timed out --
// that last one because a shell still busy with the previous command would
// return the next command's marker in the wrong place.

import { spawn } from 'node:child_process';
import { randomBytes } from 'node:crypto';

/** How long a session may sit unused before the pool closes it. */
const SESSION_IDLE_MS =
  Number(process.env.DSH_SESSION_IDLE_MS) > 0 ? Number(process.env.DSH_SESSION_IDLE_MS) : 30 * 60 * 1000;

/** The marker line the default (POSIX) session protocol prints. */
function defaultMarker(nonce) {
  return `printf '\\n__DSS_${nonce}__%s\\n' "$?"`;
}

export class Sessions {
  constructor() {
    this.byKey = new Map();
  }

  /** The key a (owner, surface, name) triple shares. */
  static key(owner, surface, name) {
    return `${owner ?? 'default'}|${surface}|${name ?? 'default'}`;
  }

  /**
   * Get the session, opening it when it is the first call.
   * @param options - owner, surface id, spec, env, cwd, name.
   * @returns the session record, ready to take a command.
   */
  open({ owner, surface, spec, env, cwd, name }) {
    const key = Sessions.key(owner, surface, name);
    const existing = this.byKey.get(key);
    if (existing !== undefined && !existing.dead) return existing;
    if (existing !== undefined) this.byKey.delete(key);

    const args = spec.session.args;
    const child = spawn(spec.exe, args, {
      env,
      cwd: cwd || undefined,
      stdio: ['pipe', 'pipe', 'pipe'],
    });
    const session = {
      key,
      owner: owner ?? 'default',
      surface,
      spec,
      name: name ?? 'default',
      child,
      buffer: '',
      pending: null,
      openAt: Date.now(),
      lastUsed: Date.now(),
      dead: false,
      queue: Promise.resolve(),
    };
    child.stdout?.on('data', (chunk) => this.absorb(session, chunk.toString('utf8')));
    child.stderr?.on('data', (chunk) => this.absorb(session, chunk.toString('utf8')));
    child.on('close', () => {
      session.dead = true;
      if (session.pending !== null) {
        session.pending.resolve({ output: '', exitCode: null, closed: true });
        session.pending = null;
      }
    });
    child.on('error', () => {
      session.dead = true;
    });
    this.byKey.set(key, session);
    return session;
  }

  /** Feed a chunk to whoever is waiting for the marker. */
  absorb(session, text) {
    session.buffer += text;
    const waiter = session.pending;
    if (waiter === null) return;
    const index = session.buffer.indexOf(waiter.needle);
    if (index === -1) return;
    const rest = session.buffer.slice(index + waiter.needle.length);
    const line = /^(\d+)\r?\n/.exec(rest);
    if (line === null) return;
    const exitCode = Number(line[1]);
    const output = session.buffer.slice(0, index).replace(/^\r?\n/, '').replace(/\n+$/, '');
    session.buffer = rest.slice(line[0].length);
    session.pending = null;
    clearTimeout(waiter.timer);
    waiter.resolve({ output, exitCode, closed: false });
  }

  /**
   * Run one command in the session and wait for its marker.
   *
   * Calls are serialised per session: two commands interleaved into one shell
   * would each get the other's output, and the marker protocol cannot tell
   * them apart.
   * @param session - the record `open` returned.
   * @param command - the command text.
   * @param timeoutMs - the budget for this command.
   * @returns output, exit code, and whether the shell closed underneath.
   */
  run(session, command, timeoutMs) {
    const next = session.queue.then(
      () => this.dispatch(session, command, timeoutMs),
      () => this.dispatch(session, command, timeoutMs),
    );
    // Keep the chain alive even when one command rejects.
    session.queue = next.catch(() => {});
    return next;
  }

  dispatch(session, command, timeoutMs) {
    if (session.dead) {
      return Promise.resolve({ output: '', exitCode: null, closed: true, dead: true });
    }
    const nonce = randomBytes(6).toString('hex');
    const needle = `__DSS_${nonce}__`;
    const marker = session.spec?.session?.marker;
    const markerLine = typeof marker === 'function' ? marker(nonce) : defaultMarker(nonce);
    session.lastUsed = Date.now();

    return new Promise((resolve, reject) => {
      const timer = setTimeout(() => {
        session.pending = null;
        // A shell still busy would misplace the next marker: close it instead.
        this.drop(session);
        reject(new Error(`session command timed out after ${timeoutMs}ms`));
      }, timeoutMs);
      timer.unref?.();

      session.pending = {
        needle,
        timer,
        resolve: (result) => {
          session.lastUsed = Date.now();
          resolve(result);
        },
      };
      try {
        session.child.stdin.write(`${command}\n`);
        session.child.stdin.write(`${markerLine}\n`);
      } catch (error) {
        clearTimeout(timer);
        session.pending = null;
        this.drop(session);
        reject(error);
      }
    });
  }

  /** Close one session and forget it. */
  drop(session) {
    session.dead = true;
    this.byKey.delete(session.key);
    try {
      session.child.kill('SIGKILL');
    } catch {
      // already gone
    }
  }

  /** Close every idle session. Returns how many were closed. */
  reap(now = Date.now()) {
    let closed = 0;
    for (const session of [...this.byKey.values()]) {
      if (now - session.lastUsed > SESSION_IDLE_MS) {
        this.drop(session);
        closed += 1;
      }
    }
    return closed;
  }

  /** Close every session that belongs to one owner. */
  dropOwner(owner) {
    for (const session of [...this.byKey.values()]) {
      if (session.owner === owner) this.drop(session);
    }
  }

  /** Close everything. Called when the plugin unloads. */
  closeAll() {
    for (const session of [...this.byKey.values()]) this.drop(session);
  }

  /** The sessions currently open, for the surfaces report. */
  list() {
    return [...this.byKey.values()].map((session) => ({
      surface: session.surface,
      name: session.name,
      owner: session.owner,
      idleMs: Date.now() - session.lastUsed,
      dead: session.dead,
    }));
  }
}

export { SESSION_IDLE_MS };
