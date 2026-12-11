# SPDX-License-Identifier: GPL-3.0-only
"""Host Linux PTY integration test; this does not prove Android/PRoot compatibility."""
import base64
import os
from pathlib import Path
import select
import shlex
import subprocess
import sys
import time
import unittest

BRIDGE = Path(__file__).resolve().parents[2] / "app/src/fdroid/assets/project_pty.py"


@unittest.skipUnless(sys.platform.startswith("linux"), "Linux PTY required")
class ProjectPtyTest(unittest.TestCase):
    def test_real_tty_input_resize_and_exit(self):
        child = (
            'import os, sys; '
            'assert all(os.isatty(fd) for fd in (0, 1, 2)); '
            'assert os.tcgetpgrp(0) == os.getpgrp(); '
            'print("CHILD_READY", flush=True); '
            'line = input(); '
            'size = os.get_terminal_size(0); '
            'print("RESULT:" + line + ":" + str(size.columns) + "x" + str(size.lines), flush=True); '
            'sys.exit(7)'
        )
        command = shlex.quote(sys.executable) + " -c " + shlex.quote(child)
        proc = subprocess.Popen(
            [sys.executable, "-I", "-S", "-u", str(BRIDGE), command],
            stdin=subprocess.PIPE, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
        )
        received = bytearray()

        def read_until(marker):
            deadline = time.monotonic() + 8
            while marker not in received:
                remaining = deadline - time.monotonic()
                self.assertGreater(remaining, 0, repr(received))
                ready, _, _ = select.select([proc.stdout], [], [], remaining)
                self.assertTrue(ready, repr(received))
                data = os.read(proc.stdout.fileno(), 4096)
                self.assertTrue(data, repr(received))
                received.extend(data)

        try:
            read_until(b"AGORA_PTY_READY\n")
            read_until(b"CHILD_READY")
            proc.stdin.write(b"W 31 91\nD " + base64.b64encode(b"fixture\n") + b"\n")
            proc.stdin.flush()
            read_until(b"RESULT:fixture:91x31")
            self.assertEqual(7, proc.wait(timeout=8))
        finally:
            if proc.poll() is None:
                proc.kill()
                proc.wait(timeout=5)
            proc.stdin.close()
            proc.stdout.close()


if __name__ == "__main__":
    unittest.main()
