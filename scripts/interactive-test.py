#!/usr/bin/env python3
"""
Test the interactive console of the installed plugin in a pseudo-terminal:
multi-line editing, history recall, and Ctrl+C / Ctrl+D handling.

Usage: scripts/interactive-test.py

Uses `nextflow` from the PATH and honours NXF_HOME and NXF_VER. Install
the plugin first with `make install`.
"""
import fcntl, os, pty, re, select, struct, sys, tempfile, termios, time

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
VERSION = open(os.path.join(ROOT, 'VERSION')).read().strip()
NXF_HOME = os.environ.get('NXF_HOME', os.path.expanduser('~/.nextflow'))

UP = '\x1bOA'
CTRL_A = '\x01'
CTRL_C = '\x03'
CTRL_D = '\x04'

failures = []


def strip(data):
    out = data.decode(errors='replace')
    out = re.sub(r'\x1b\[[0-9;?]*[ -/]*[@-~]', '', out)
    out = re.sub(r'\x1b[=>]', '', out)
    return out.replace('\r', '')


class Repl:
    def __init__(self):
        env = dict(os.environ, NXF_AGENT_MODE='false', TERM='xterm-256color')
        self.pid, self.fd = pty.fork()
        if self.pid == 0:
            os.chdir(tempfile.mkdtemp())
            os.execvpe('nextflow', ['nextflow', 'plugin', f'nf-repl@{VERSION}:run'], env)
        fcntl.ioctl(self.fd, termios.TIOCSWINSZ, struct.pack('HHHH', 40, 120, 0, 0))
        self.buf = b''
        self.mark = 0

    def read_until(self, pattern, timeout=30):
        """Read until the output since the last step matches the pattern."""
        end = time.time() + timeout
        while time.time() < end:
            if re.search(pattern, strip(self.buf[self.mark:])):
                return True
            r, _, _ = select.select([self.fd], [], [], 0.2)
            if r:
                try:
                    data = os.read(self.fd, 4096)
                except OSError:
                    return False
                if not data:
                    return False
                self.buf += data
        return False

    def step(self, name, keys, expect, timeout=30):
        """Send keys and check that the output matches the expected pattern."""
        self.mark = len(self.buf)
        for k in keys:
            os.write(self.fd, k.encode())
            time.sleep(0.3)
        ok = self.read_until(expect, timeout)
        print(f"{'PASS' if ok else 'FAIL'}: {name}")
        if not ok:
            failures.append(name)
            print('  output: ' + strip(self.buf[self.mark:]).replace('\n', '\n          '))

    def wait(self, timeout=15):
        end = time.time() + timeout
        while time.time() < end:
            # drain output so that the process doesn't block on a full pty
            r, _, _ = select.select([self.fd], [], [], 0.2)
            if r:
                try:
                    os.read(self.fd, 4096)
                except OSError:
                    pass
            pid, status = os.waitpid(self.pid, os.WNOHANG)
            if pid:
                return os.waitstatus_to_exitcode(status)
        os.kill(self.pid, 9)
        return None


def main():
    history = os.path.join(NXF_HOME, 'repl-history')
    if os.path.exists(history):
        os.remove(history)

    repl = Repl()
    if not repl.read_until(r'nf> ', 120):
        sys.exit('FAIL: no prompt\n' + strip(repl.buf))

    repl.step('incomplete line shows a continuation prompt',
        ['channel.of(1, 2, 3).map { n ->\r'], r'\.\.\. ')
    repl.step('second line shows a continuation prompt',
        ['n * 2\r'], r'\.\.\. ')
    repl.step('edit the first line of the buffer and submit',
        ['}', UP, UP, CTRL_A, 'ch = ', '\r'], r'\[2, 4, 6\]\nnf> ')
    repl.step('the edit assigned the variable',
        ['ch\r'], r'\[2, 4, 6\]\nnf> ')
    repl.step('Up recalls the whole multi-line snippet',
        [UP, UP], r'\{ n ->\n\.\.\. n \* 2\n\.\.\. \}')
    repl.step('recalled snippet runs',
        ['\r'], r'\[2, 4, 6\]\nnf> ')
    repl.step('Ctrl+C discards half-typed input',
        ['ch.map { n ->', CTRL_C, 'ch\r'], r'\[2, 4, 6\]\nnf> ')
    repl.step('long-running snippet runs',
        ['channel.interval("100ms").view()\r'], r'\n3\n')
    repl.step('Ctrl+C cancels a running snippet',
        [CTRL_C], r'Interrupted\nnf> ')
    repl.step('variables are kept after an interrupt',
        ['ch\r'], r'\[2, 4, 6\]\nnf> ')
    repl.step('bracketed paste runs as a single snippet',
        ['\x1b[200~a = channel.of(1, 2)\n.map { n -> n * 3 }\x1b[201~', '\r'], r'\[3, 6\]\nnf> ')

    os.write(repl.fd, CTRL_D.encode())
    status = repl.wait()
    print(f"{'PASS' if status == 0 else 'FAIL'}: Ctrl+D exits with status 0 (got {status})")
    if status != 0:
        failures.append('Ctrl+D')

    entries = open(history).read() if os.path.exists(history) else ''
    ok = 'ch = channel.of(1, 2, 3).map { n ->\\nn * 2\\n}' in entries
    print(f"{'PASS' if ok else 'FAIL'}: history stores the whole snippet")
    if not ok:
        failures.append('history')

    if failures:
        sys.exit(f'{len(failures)} check(s) failed')


main()
