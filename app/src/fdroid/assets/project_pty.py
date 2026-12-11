# SPDX-License-Identifier: GPL-3.0-only
"""Line-framed control over stdin, raw PTY output over stdout. Executed by guest python3 -I -S."""
import base64
import errno
import fcntl
import os
import pty
import select
import struct
import sys
import termios


def size(fd, rows, cols):
    if not (2 <= rows <= 500 and 2 <= cols <= 500):
        raise ValueError("Invalid PTY dimensions")
    fcntl.ioctl(fd, termios.TIOCSWINSZ, struct.pack("HHHH", rows, cols, 0, 0))


def output(data):
    while data:
        data = data[os.write(1, data):]


def main():
    ready, signal_ready = os.pipe()
    pid, master = pty.fork()
    if pid == 0:
        os.close(ready)
        try:
            if not all(os.isatty(fd) for fd in (0, 1, 2)) or os.tcgetpgrp(0) != os.getpgrp():
                raise OSError("No controlling terminal")
            size(0, 24, 80)
            # Conservative terminfo: the app implements an ANSI screen subset, not xterm.
            os.environ["TERM"] = "ansi"
            os.write(signal_ready, b"1")
            os.close(signal_ready)
            os.execl("/bin/sh", "sh", "-c", sys.argv[1])
        except BaseException as exc:
            os.write(2, ("PTY child: " + str(exc) + "\n").encode())
            os._exit(126)

    os.close(signal_ready)
    established = os.read(ready, 1) == b"1"
    os.close(ready)
    if established:
        output(b"AGORA_PTY_READY\n")
    fcntl.fcntl(master, fcntl.F_SETFL, fcntl.fcntl(master, fcntl.F_GETFL) | os.O_NONBLOCK)
    control = b""
    pending = bytearray()
    try:
        while True:
            reads = [master] if len(pending) >= 32768 else [master, 0]
            readable, writable, _ = select.select(reads, [master] if pending else [], [])
            if master in readable:
                try:
                    data = os.read(master, 8192)
                except OSError as exc:
                    if exc.errno == errno.EIO:
                        break
                    raise
                if not data:
                    break
                output(data)
            if master in writable:
                try:
                    del pending[:os.write(master, pending)]
                except BlockingIOError:
                    pass
            if 0 in readable:
                data = os.read(0, 4096)
                if not data:
                    break
                control += data
                while b"\n" in control:
                    frame, control = control.split(b"\n", 1)
                    if frame.startswith(b"D "):
                        pending.extend(base64.b64decode(frame[2:], validate=True))
                    elif frame.startswith(b"W "):
                        rows, cols = frame[2:].split()
                        size(master, int(rows), int(cols))
                    else:
                        raise ValueError("Invalid terminal frame")
                if len(control) > 8192:
                    raise ValueError("Oversized terminal frame")
    finally:
        os.close(master)
    _, status = os.waitpid(pid, 0)
    return os.WEXITSTATUS(status) if os.WIFEXITED(status) else 128 + os.WTERMSIG(status)


sys.exit(main())
