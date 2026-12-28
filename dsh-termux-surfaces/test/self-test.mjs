// The self-test: no host needed, one short command per present face.
//
// It mounts the plugin on a fake cordis context, captures the tool definition,
// and calls `execute` exactly the way the harness would. A face that is absent
// is a fact about the machine, so the test only requires the absent ones to
// refuse honestly; a face that is present must actually answer.

import { resolveSurfaces } from '../lib/surfaces.js';
import { apply } from '../lib/index.js';

let passed = 0;
let failed = 0;
const failures = [];

function check(label, condition, detail = '') {
  if (condition) {
    passed += 1;
    process.stdout.write(`  ok   ${label}\n`);
  } else {
    failed += 1;
    failures.push(`${label}${detail ? ` -- ${detail}` : ''}`);
    process.stdout.write(`  FAIL ${label}${detail ? ` -- ${detail}` : ''}\n`);
  }
}

/** Mount the plugin and hand back the tool definition. */
function mount() {
  const tools = [];
  const disposers = [];
  const ctx = {
    tools: { register: (definition) => (tools.push(definition), () => {}) },
    effect: (fn) => {
      const dispose = fn();
      if (typeof dispose === 'function') disposers.push(dispose);
    },
    logger: { warn() {} },
  };
  apply(ctx, {});
  if (tools.length !== 1) throw new Error(`expected one tool, got ${tools.length}`);
  return {
    tool: tools[0],
    dispose() {
      for (const dispose of disposers.reverse()) {
        try { dispose(); } catch { /* ignore */ }
      }
    },
  };
}

const surfaces = resolveSurfaces();
const present = Object.entries(surfaces).filter(([, spec]) => spec.present);

process.stdout.write(`dsh-termux-surfaces self-test\n`);
process.stdout.write(`  ${present.length} of ${Object.keys(surfaces).length} surfaces present: ${present.map(([id]) => id).join(', ')}\n\n`);

// ---- the table ---------------------------------------------------------
process.stdout.write('table\n');
for (const [id, spec] of Object.entries(surfaces)) {
  check(`${id} has a world and a kind`, ['debian', 'termux', 'android'].includes(spec.world) && typeof spec.kind === 'string');
  check(`${id} names the path it was looked for`, typeof spec.exe === 'string' && spec.exe.startsWith('/'));
  check(`${id} carries a summary and a guide`, typeof spec.summary === 'string' && spec.summary.length > 10 && typeof spec.guide === 'string');
}
check('a session face carries an argv', Object.entries(surfaces).some(([, spec]) => spec.session?.args?.length > 0));
check('only pty and tmux are interactive', Object.entries(surfaces).filter(([, spec]) => spec.capabilities?.interactive).map(([id]) => id).sort().join(',') === 'pty,tmux');

// ---- every present face actually runs ----------------------------------
process.stdout.write('\nfaces\n');
const mounted = mount();
const tool = mounted.tool;

for (const [id, spec] of present) {
  if (id === 'pty' || id === 'tmux') continue;
  const probe = spec.kind === 'interpreter' ? 'print(1)' : 'echo __dss_ok__';
  const code =
    spec.kind === 'interpreter'
      ? { python: 'print(1)', perl: 'print 1', node: 'console.log(1)' }[id]
      : probe;
  const result = await tool.execute({ action: 'run', surface: id, command: code });
  check(`${id} answered`, result.ok === true && (result.message ?? '').includes(spec.kind === 'interpreter' ? '1' : '__dss_ok__'), result.message?.slice(0, 160));
}

// ---- refusal is a result, not a throw ----------------------------------
process.stdout.write('\nrefusals\n');
const unknown = await tool.execute({ action: 'run', surface: 'nope', command: 'echo x' });
check('unknown surface is refused with the present list', unknown.ok === false && /present:/.test(unknown.message));
const noCommand = await tool.execute({ action: 'run', surface: 'bash' });
check('missing command is refused', noCommand.ok === false);

// ---- the shells are what they claim ------------------------------------
process.stdout.write('\nshell identity\n');
if (surfaces.dash.present) {
  const posix = await tool.execute({ action: 'run', surface: 'dash', command: '[[ 1 -eq 1 ]] && echo bash-ism-worked' });
  check('dash rejects a bash-ism', posix.ok === false, posix.message?.slice(0, 120));
}
if (surfaces.bash.present) {
  const bash = await tool.execute({ action: 'run', surface: 'bash', command: '[[ 1 -eq 1 ]] && echo bash-ism-worked' });
  check('bash accepts the same bash-ism', bash.ok === true && bash.message.includes('bash-ism-worked'));
}

// ---- a session keeps state ---------------------------------------------
process.stdout.write('\nsession\n');
if (surfaces.bash.present) {
  const first = await tool.execute({
    action: 'run',
    surface: 'bash',
    session: 'selftest',
    session_reset: true,
    command: 'cd /tmp && export DSS_PROBE=41',
  });
  check('session command 1 ok', first.ok === true, first.message);
  const second = await tool.execute({
    action: 'run',
    surface: 'bash',
    session: 'selftest',
    command: 'echo "$DSS_PROBE:$(pwd)"',
  });
  check('session kept cwd and variable', /41:\/tmp/.test(second.message), second.message?.trim());
}

// ---- a console answers a prompt ----------------------------------------
process.stdout.write('\nconsole\n');
if (surfaces.pty.present) {
  const pty = await tool.execute({
    action: 'run',
    surface: 'pty',
    command: 'printf "Continue? "; read -r answer; echo "answer:$answer"',
    send: ['y\n'],
    settle_ms: 800,
    timeout_ms: 15000,
  });
  check('pty ran and answered the prompt', pty.ok === true && /answer:y/.test(pty.message ?? ''), (pty.message ?? '').slice(0, 200));
}

if (surfaces.tmux.present) {
  const tmux = await tool.execute({
    action: 'run',
    surface: 'tmux',
    command: 'echo tmux-ok',
    settle_ms: 1200,
  });
  check('tmux captured the screen', tmux.ok === true && /tmux-ok/.test(tmux.message ?? ''), (tmux.message ?? '').slice(0, 200));
}

// ---- versions -----------------------------------------------------------
process.stdout.write('\nversions\n');
const versions = await tool.execute({ action: 'versions' });
const versioned = present.filter(([, spec]) => typeof spec.versionText === 'string').map(([id]) => id);
check('versions answers for the shells', versions.ok === true && versioned.length > 0 && versioned.every((id) => new RegExp(`(^|\\n)${id}\\s`).test(versions.message)), versions.message?.slice(0, 200));

// ---- the report ---------------------------------------------------------
process.stdout.write('\nreport\n');
const report = await tool.execute({ action: 'surfaces' });
check('surfaces report names the worlds', report.ok === true && /debian:/.test(report.message) && /android:/.test(report.message));

mounted.dispose();
process.stdout.write(`\n${passed} passed, ${failed} failed\n`);
if (failed > 0) {
  process.stdout.write(`${failures.map((line) => `  - ${line}`).join('\n')}\n`);
  process.exitCode = 1;
}
