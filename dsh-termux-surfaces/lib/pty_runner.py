#!/usr/bin/env python3
"""Run one program under a real pty and report what it printed.

The harness calls this with the path of a JSON config file:

    {"argv": [...], "cwd": "...", "env": {...},
     "send": ["y\n", ...], "settleMs": 3000, "timeoutMs": 60000,
     "maxOutputChars": 20000}

It writes one JSON object to stdout: {ok, output, exitCode, timedOut,
durationMs, truncated}. Nothing else goes to stdout -- the caller parses it.

Why a pty at all: a program that checks isatty (apt asking for confirmation,
a REPL, top) refuses a pipe. The pty makes it believe a person is there, and
`send` is what that person would type.
"""

import json
import os
import pty
import re
import select
import signal
import sys
import time

# Escape sequences a terminal would interpret; a transcript should keep the
# text and drop the choreography.
ANSI = re.compile(
    r"\x1b\[[0-9;?]*[a-zA-Z]"      # CSI ... final byte
    r"|\x1b\][^\x07\x1b]*(\x07|\x1b\\)?"  # OSC ... BEL/ST
    r"|\x1b[()][A-Za-z0-9]"        # charset selection
    r"|\x1b[=>]"                   # keypad modes
)


def clean(text):
    text = ANSI.sub("", text)
    text = text.replace("\r\n", "\n").replace("\r", "")
    # Terminals pad with spaces; a transcript does not need them.
    return "\n".join(line.rstrip() for line in text.split("\n"))


def main():
    with open(sys.argv[1], "r", encoding="utf-8") as handle:
        cfg = json.load(handle)

    argv = cfg["argv"]
    cwd = cfg.get("cwd") or None
    env = cfg.get("env") or None
    sends = [str(item) for item in (cfg.get("send") or [])]
    settle = float(cfg.get("settleMs") or 3000) / 1000.0
    timeout = float(cfg.get("timeoutMs") or 60000) / 1000.0
    max_chars = int(cfg.get("maxOutputChars") or 20000)

    started = time.time()
    pid, fd = pty.fork()
    if pid == 0:  # child
        try:
            if cwd:
                os.chdir(cwd)
            os.execvpe(argv[0], argv, env if env is not None else os.environ)
        except Exception as error:  # noqa: BLE001 - report, never trace back into the pty
            os.write(2, f"cannot exec {argv[0]}: {error}".encode())
            os._exit(127)

    buffer = bytearray()
    sent = 0
    next_send = started + settle
    timed_out = False
    status = None

    while True:
        now = time.time()
        if now - started > timeout:
            timed_out = True
            break

        if sent < len(sends) and now >= next_send:
            try:
                os.write(fd, sends[sent].encode())
            except OSError:
                pass
            sent += 1
            next_send = now + 0.25

        ready, _, _ = select.select([fd], [], [], 0.05)
        if ready:
            try:
                chunk = os.read(fd, 65536)
            except OSError:
                chunk = b""
            if not chunk:
                break
            buffer.extend(chunk)

        waited, code = os.waitpid(pid, os.WNOHANG)
        if waited == pid:
            status = code
            deadline = time.time() + 0.3
            while time.time() < deadline:
                ready, _, _ = select.select([fd], [], [], 0.05)
                if not ready:
                    continue
                try:
                    chunk = os.read(fd, 65536)
                except OSError:
                    break
                if not chunk:
                    break
                buffer.extend(chunk)
            break

    if timed_out:
        try:
            os.kill(pid, signal.SIGKILL)
        except OSError:
            pass
        try:
            _, status = os.waitpid(pid, 0)
        except OSError:
            status = None

    text = clean(buffer.decode("utf-8", "replace"))
    truncated = len(text) > max_chars
    result = {
        "ok": True,
        "output": text[:max_chars],
        "exitCode": os.waitstatus_to_exitcode(status) if status is not None else None,
        "timedOut": timed_out,
        "durationMs": int((time.time() - started) * 1000),
        "truncated": truncated,
    }
    sys.stdout.write(json.dumps(result))
    sys.stdout.flush()


if __name__ == "__main__":
    main()
