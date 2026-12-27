"""Owner-side on-demand pipe. Only project the three fixed read operations."""
from pathlib import Path
import select
import shlex
import subprocess
import sys
from dash_source import LIMIT, REQUEST

# The dynamic service's private state directory needs privilege for connect only.
CONNECT = """
import os, socket, sys
s = socket.socket(socket.AF_UNIX)
s.connect('/var/lib/house-view/board.sock')
os.setgroups([])
os.setgid(65534)
os.setuid(65534)
with s.makefile('rb') as stream:
    while True:
        request = stream.readline(40)
        if not request: break
        sys.stdout.buffer.write(request)
        sys.stdout.buffer.flush()
        response = sys.stdin.buffer.readline(524289)
        if not response.endswith(b'\\n'): break
        s.sendall(response)
"""


def link(alias, command):
    return subprocess.Popen(["/usr/bin/ssh", "-T", "-oBatchMode=yes", "-oStrictHostKeyChecking=yes",
                             "-oConnectTimeout=6", "-oServerAliveInterval=15", "-oServerAliveCountMax=2",
                             "-oClearAllForwardings=yes", "-oForwardAgent=no", "--", alias, shlex.join(command)],
                            stdin=subprocess.PIPE, stdout=subprocess.PIPE)


def stop(proc):
    if proc is not None:
        proc.stdin.close()
        proc.stdout.close()
        try:
            proc.wait(timeout=2)
        except subprocess.TimeoutExpired:
            proc.kill()
            proc.wait()


def relay(gateway, collector):
    source = Path(__file__).with_name("dash_source.py").read_text()
    worker = None
    remote = link(gateway, ["sudo", "-n", "/usr/bin/python3", "-B", "-u", "-c", CONNECT])
    try:
        while True:
            line = remote.stdout.readline(40)
            if not line or not REQUEST.fullmatch(line.decode("ascii")):
                break
            if worker is None or worker.poll() is not None:
                stop(worker)
                worker = link(collector, ["runuser", "-u", "house-view-collector", "--",
                                          "/usr/bin/python3", "-B", "-u", "-c", source])
            worker.stdin.write(line)
            worker.stdin.flush()
            if not select.select([worker.stdout], [], [], 9)[0]:
                break
            response = worker.stdout.readline(LIMIT+1)
            if not response.endswith(b"\n") or len(response) > LIMIT:
                break
            remote.stdin.write(response)
            remote.stdin.flush()
    finally:
        stop(worker)
        stop(remote)


if __name__ == "__main__":
    relay(*sys.argv[1:])
