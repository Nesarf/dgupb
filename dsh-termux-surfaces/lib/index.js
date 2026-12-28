// dsh-termux-surfaces -- a Debian-in-Termux machine's execution surfaces, as
// one tool.
//
// The machine has three userlands that are easy to confuse and expensive to
// reach by hand:
//
//   debian   the PRoot rootfs the harness runs in -- apt, glibc, /usr/bin
//   termux   the Android-side Termux tree -- bionic, clang, php, ruby, SDK
//   android  /system/bin -- getprop, cmd, input, logcat
//
// A session that reaches for the wrong one gets `command not found` or, worse,
// a same-named binary that behaves differently. The tool makes the world an
// explicit argument, and gives each face the environment that world implies.
//
// What it deliberately is not: a terminal emulator. The pty and tmux faces are
// about programs that check isatty, not about drawing anything.

import { Sessions, SESSION_IDLE_MS } from './sessions.js';
import { buildArgv, runOnce } from './runner.js';
import { closeTerminal, listTerminals, runPty, runTmux } from './console.js';
import { envFor, resolveSurfaces, surfaceSpecs } from './surfaces.js';

export const name = 'dsh-termux-surfaces';
export const inject = ['tools'];

/** How often the idle-session sweep runs on its own clock. */
const SWEEP_MS = Math.max(60_000, Math.floor(SESSION_IDLE_MS / 6));

/** The description: short enough to read, complete enough to choose with. */
function toolDescription(surfaces) {
  const byWorld = new Map();
  for (const [id, spec] of Object.entries(surfaces)) {
    if (!spec.present) continue;
    if (!byWorld.has(spec.world)) byWorld.set(spec.world, []);
    byWorld.get(spec.world).push(id);
  }
  const present = [...byWorld.entries()].map(([world, ids]) => `${world}: ${ids.join(', ')}`).join(' | ');
  const absent = Object.entries(surfaces)
    .filter(([, spec]) => !spec.present)
    .map(([id]) => id);
  return [
    'Run one command on one of this machine\'s execution surfaces, and report which surfaces exist.',
    '',
    `Present here: ${present || 'none'}.` +
      (absent.length > 0 ? ` Absent: ${absent.join(', ')}.` : ''),
    '',
    'This is a Debian-in-Termux machine, so the same command can exist three times with different behaviour. ' +
      '`debian` faces run in the PRoot rootfs (apt, glibc); `termux` runs in the Android-side Termux userland ' +
      '(bionic, clang/NDK, php/ruby/lua, $PREFIX, /sdcard); `android` runs /system/bin (getprop, cmd, pm, input, logcat).',
    '',
    'pick a face by the world the job belongs to:',
    '- ordinary shell work: bash. POSIX-cleanliness: dash. sh compatibility: busybox.',
    '- Python/perl/JS: the debian interpreters (the same runtime the harness uses).',
    '- Android SDK/NDK, termux packages, /sdcard, bionic binaries: termux.',
    '- device facts, packages, UI, logs: android.',
    '- a program that checks isatty or asks a question: pty (pass send).',
    '- a terminal that must survive the call, or a TUI to look at: tmux.',
    '',
    'A command travels as ONE argument to the shell, so quoting is not re-parsed. Give `cwd` instead of ' +
      '`cd`. A timeout is reported as a timeout, with the output collected so far. Pass `session` to keep ' +
      'one shell alive across calls so cd and exported variables persist (not for fish, interpreters, pty, android).',
  ].join('\n');
}

/** Human-readable rows for action="surfaces". */
function surfaceReport(surfaces, sessions) {
  const lines = [];
  for (const world of ['debian', 'termux', 'android']) {
    const rows = Object.entries(surfaces).filter(([, spec]) => spec.world === world);
    if (rows.length === 0) continue;
    lines.push(`${world}:`);
    for (const [id, spec] of rows) {
      const state = spec.present ? 'present' : 'absent ';
      const where = spec.present ? spec.exe : spec.absent;
      lines.push(`  ${id.padEnd(9)} ${state}  ${spec.kind.padEnd(11)} ${where}`);
      lines.push(`            ${spec.summary}`);
    }
  }
  const open = sessions.list();
  if (open.length > 0) {
    lines.push('');
    lines.push('open sessions:');
    for (const entry of open) {
      lines.push(`  ${entry.surface}/${entry.name} idle ${Math.round(entry.idleMs / 1000)}s`);
    }
  }
  return lines.join('\n');
}

/**
 * The one object shape this tool returns.
 *
 * A tool result is rendered from `output.schema`, so every branch has to agree
 * on one shape; `shaped` is the single place that enforces it. Only the fields
 * that carry a value are kept -- an `exitCode: null` would have to be declared
 * as a nullable type for no reader's benefit. `stdout`/`stderr` are not
 * repeated here: the framed text in `message` already contains them, and a
 * result that says everything twice costs the caller twice.
 */
const OUTPUT_SCHEMA = {
  type: 'object',
  required: ['ok', 'message'],
  additionalProperties: false,
  properties: {
    ok: { type: 'boolean' },
    message: { type: 'string' },
    surface: { type: 'string' },
    session: { type: 'string' },
    exitCode: { type: 'integer' },
    durationMs: { type: 'integer' },
    timedOut: { type: 'boolean' },
    truncated: { type: 'boolean' },
  },
};

/** Fold a branch result into the declared output shape. */
function shaped(value) {
  const result = { ok: value?.ok === true, message: String(value?.message ?? '') };
  for (const key of ['surface', 'session']) {
    if (typeof value?.[key] === 'string' && value[key] !== '') result[key] = value[key];
  }
  for (const key of ['exitCode', 'durationMs']) {
    if (Number.isInteger(value?.[key])) result[key] = value[key];
  }
  for (const key of ['timedOut', 'truncated']) {
    if (value?.[key] === true) result[key] = true;
  }
  return result;
}

/** The tool contract. */
function tool(surfaces, sessions, log) {
  const definition = {
    name: 'shell_surfaces',
    description: toolDescription(surfaces),
    output: {
      schema: OUTPUT_SCHEMA,
      render: (_args, value) => [{ type: 'text', text: value.message }],
    },
    parameters: {
      type: 'object',
      additionalProperties: false,
      properties: {
        action: {
          type: 'string',
          enum: ['run', 'surfaces', 'versions', 'terminals'],
          description:
            'run = execute one command on one surface (default when `command` is given); surfaces = list every ' +
            'face, present or absent, with the path it was looked for; versions = ask each present face what ' +
            'version it is; terminals = list (and with kill: true, close) the kept tmux sessions',
        },
        surface: {
          type: 'string',
          description:
            'which face to run on (required for action=run); action="surfaces" lists the ids this machine has',
        },
        command: {
          type: 'string',
          description: 'the command text, passed to that face as one argument (required for action=run)',
        },
        cwd: {
          type: 'string',
          description: 'working directory for the command; relative paths resolve against the harness cwd',
        },
        timeout_ms: {
          type: 'number',
          description: 'budget for the command, default 120000 for a face and 60000 for pty/tmux',
        },
        max_output_chars: {
          type: 'number',
          description: 'cap on returned characters per stream, default 20000',
        },
        session: {
          type: 'string',
          description:
            'run inside a persistent shell of that name, so cd and exported variables survive between calls; ' +
            'the shell is per (agent, surface, name)',
        },
        session_reset: {
          type: 'boolean',
          description: 'with session: close any existing shell of that name first and start clean',
        },
        send: {
          type: 'array',
          items: { type: 'string' },
          description:
            'pty/tmux only: text typed into the terminal after it settles, in order; a trailing \\n means Enter',
        },
        settle_ms: {
          type: 'number',
          description: 'pty/tmux only: how long to let the program start before the first send, default 3000/2500',
        },
        keep: {
          type: 'boolean',
          description: 'tmux only: leave the session alive after the call (default false), so the next call can reattach',
        },
        terminal: {
          type: 'string',
          description: 'tmux only: the session name to create or reuse (default: a fresh random one)',
        },
        kill: {
          type: 'boolean',
          description: 'with action="terminals": close the kept tmux sessions (all of them) instead of listing',
        },
        refresh: {
          type: 'boolean',
          description: 'with action="surfaces": re-scan instead of using the table resolved at start-up',
        },
      },
    },

    async execute(args, exec) {
      const owner = exec?.agent?.id ?? 'default';
      const action =
        typeof args?.action === 'string' && args.action !== ''
          ? args.action
          : typeof args?.command === 'string'
            ? 'run'
            : 'surfaces';
      const fresh = resolveSurfaces();

      if (action === 'surfaces') {
        const rows = Object.entries(fresh).map(([id, spec]) => ({
          id,
          world: spec.world,
          kind: spec.kind,
          present: spec.present,
          exe: spec.exe,
          lookedFor: spec.present ? spec.exe : spec.absent,
          summary: spec.summary,
          capabilities: spec.capabilities,
        }));
        return {
          ok: true,
          action,
          message: surfaceReport(fresh, sessions),
          surfaces: rows,
          present: rows.filter((row) => row.present).map((row) => row.id),
        };
      }

      if (action === 'versions') {
        const rows = [];
        for (const [id, spec] of Object.entries(fresh)) {
          if (!spec.present || typeof spec.versionText !== 'string') continue;
          const result = await runOnce({
            argv: buildArgv(spec, spec.versionText),
            env: envFor(spec.world),
            timeoutMs: 15_000,
            maxOutputChars: 200,
          });
          const text = (result.stdout || result.stderr || '').trim().split('\n')[0] ?? '';
          rows.push({ id, world: spec.world, version: text, ok: result.ok });
        }
        return {
          ok: true,
          action,
          message: rows.map((row) => `${row.id.padEnd(9)} ${row.version || '(no answer)'}`).join('\n'),
          versions: rows,
        };
      }

      if (action === 'terminals') {
        if (args?.kill === true) {
          const closed = await closeTerminal(undefined, process.env, true);
          return {
            ok: true,
            action,
            message: closed.length === 0 ? 'no kept terminals to close' : `closed: ${closed.join(', ')}`,
            closed,
          };
        }
        const open = await listTerminals(process.env);
        return {
          ok: true,
          action,
          message:
            open.length === 0
              ? 'no kept terminals; a tmux call with keep: true leaves one behind'
              : open.map((entry) => `${entry.name}`).join('\n'),
          terminals: open,
        };
      }

      if (action !== 'run') {
        return { ok: false, message: `unknown action ${action}; use run, surfaces, versions or terminals` };
      }

      // ---- action=run ------------------------------------------------
      const surfaceId = typeof args?.surface === 'string' ? args.surface : '';
      const spec = fresh[surfaceId];
      if (spec === undefined) {
        return {
          ok: false,
          message:
            `no surface named ${surfaceId || '(none given)'}. present: ` +
            Object.entries(fresh)
              .filter(([, entry]) => entry.present)
              .map(([id]) => id)
              .join(', '),
        };
      }
      if (!spec.present) {
        return { ok: false, message: `surface ${surfaceId} is not on this machine: ${spec.absent}` };
      }

      const command = typeof args?.command === 'string' ? args.command : '';
      const timeoutMs =
        typeof args?.timeout_ms === 'number' && args.timeout_ms > 0
          ? args.timeout_ms
          : surfaceId === 'pty' || surfaceId === 'tmux'
            ? 60_000
            : 120_000;
      const maxOutputChars =
        typeof args?.max_output_chars === 'number' && args.max_output_chars > 0
          ? args.max_output_chars
          : 20_000;
      const cwd = typeof args?.cwd === 'string' && args.cwd !== '' ? args.cwd : undefined;
      const env = envFor(spec.world);

      // A console and a terminal take a program, not a shell line; their own
      // modules own the argv shape.
      if (surfaceId === 'pty') {
        if (command === '') {
          return { ok: false, message: 'pty needs a command: what to run inside the console' };
        }
        const result = await runPty({
          command,
          cwd,
          env,
          send: Array.isArray(args?.send) ? args.send.map(String) : [],
          settleMs: typeof args?.settle_ms === 'number' ? args.settle_ms : 3000,
          timeoutMs,
          maxOutputChars,
        });
        return {
          ok: result.ok,
          action,
          surface: surfaceId,
          exitCode: result.exitCode,
          timedOut: result.timedOut,
          durationMs: result.durationMs,
          message:
            (result.ok ? 'pty transcript' : `pty failed: ${result.error}`) +
            (result.timedOut ? ' (timed out)' : '') +
            '\n' +
            result.output,
          stdout: result.output,
          stderr: '',
        };
      }

      if (surfaceId === 'tmux') {
        const result = await runTmux({
          command,
          name: typeof args?.terminal === 'string' ? args.terminal : undefined,
          cwd,
          env,
          send: Array.isArray(args?.send) ? args.send.map(String) : [],
          settleMs: typeof args?.settle_ms === 'number' ? args.settle_ms : 2500,
          keep: args?.keep === true,
        });
        return {
          ok: result.ok,
          action,
          surface: surfaceId,
          session: result.session,
          durationMs: result.durationMs,
          message:
            (result.ok ? 'tmux screen' : `tmux failed: ${result.error}`) +
            (result.kept ? ` (kept as ${result.session})` : '') +
            '\n' +
            result.output,
          stdout: result.output,
          stderr: '',
        };
      }

      if (command === '') {
        return { ok: false, message: `${surfaceId} needs a command` };
      }

      // A persistent shell, when asked for and when the face can carry one.
      const sessionName = typeof args?.session === 'string' ? args.session : '';
      if (sessionName !== '') {
        if (spec.session === undefined) {
          return {
            ok: false,
            message:
              `surface ${surfaceId} has no persistent session (it runs one command at a time). ` +
              'Faces with a session: ' +
              Object.entries(fresh)
                .filter(([, entry]) => entry.present && entry.session !== undefined)
                .map(([id]) => id)
                .join(', '),
          };
        }
        if (args?.session_reset === true) {
          sessions.dropOwner(owner);
        }
        sessions.reap();
        const session = sessions.open({ owner, surface: surfaceId, spec, env, cwd, name: sessionName });
        try {
          const result = await sessions.run(session, command, timeoutMs);
          return {
            ok: result.exitCode === 0,
            action,
            surface: surfaceId,
            session: sessionName,
            exitCode: result.exitCode,
            durationMs: 0,
            message:
              `${surfaceId}/${sessionName} exit ${result.exitCode}${result.dead ? ' (shell closed)' : ''}\n` +
              result.output,
            stdout: result.output,
            stderr: '',
          };
        } catch (error) {
          return { ok: false, action, surface: surfaceId, session: sessionName, message: String(error?.message ?? error) };
        }
      }

      const result = await runOnce({
        argv: buildArgv(spec, command),
        env,
        cwd,
        timeoutMs,
        maxOutputChars,
      });
      if (result.error !== undefined && result.stdout === '' && result.stderr === '') {
        return { ok: false, action, surface: surfaceId, message: `${surfaceId} could not start: ${result.error}` };
      }
      const parts = [];
      parts.push(
        `${surfaceId} ${result.timedOut ? 'timed out' : result.ok ? 'ok' : 'failed'} ` +
          `exit ${result.exitCode ?? '?'} in ${result.durationMs}ms` +
          (result.truncated ? ` (output truncated at ${maxOutputChars} chars)` : ''),
      );
      if (result.stdout !== '') parts.push(result.stdout.replace(/\n+$/, ''));
      if (result.stderr !== '') parts.push(`[stderr]\n${result.stderr.replace(/\n+$/, '')}`);
      return {
        ok: result.ok,
        action,
        surface: surfaceId,
        exitCode: result.exitCode,
        timedOut: result.timedOut,
        truncated: result.truncated,
        durationMs: result.durationMs,
        message: parts.join('\n'),
        stdout: result.stdout,
        stderr: result.stderr,
      };
    },
  };

  // Every branch funnels through one shape, so the declared output schema is
  // the contract rather than a hope.
  const dispatch = definition.execute.bind(definition);
  definition.execute = async (args, exec) => shaped(await dispatch(args, exec));
  return definition;
}

/**
 * Mount the unit.
 * @param ctx - the cordis context.
 * @param config - the row config (unused today; the table reads the environment).
 */
export function apply(ctx, config) {
  const sessions = new Sessions();
  const surfaces = resolveSurfaces();
  const log = (message) => ctx.logger?.warn?.(message);

  ctx.effect(() => ctx.tools.register(tool(surfaces, sessions, log)), 'dsh-termux-surfaces: tool');

  // Sessions expire on their own clock as well as before a call, so a shell
  // nobody returns to is noticed even when no other call happens.
  const timer = setInterval(() => sessions.reap(), SWEEP_MS);
  timer.unref?.();
  ctx.effect(() => () => {
    clearInterval(timer);
    sessions.closeAll();
  }, 'dsh-termux-surfaces: sessions');

  const present = Object.values(surfaces).filter((spec) => spec.present);
  if (present.length === 0) {
    log('[dsh-termux-surfaces] no surface is present on this machine');
  } else {
    log(
      `[dsh-termux-surfaces] ${present.length} of ${Object.keys(surfaces).length} surfaces present: ` +
        present.map((spec) => spec.world).filter((world, index, all) => all.indexOf(world) === index).join('/'),
    );
  }
}

export { surfaceSpecs, resolveSurfaces, envFor };
