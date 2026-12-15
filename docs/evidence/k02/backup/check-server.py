#!/usr/bin/env python3
import os
import sys

pid, port = int(sys.argv[1]), int(sys.argv[2])
proc = f"/proc/{pid}"
if os.stat(proc).st_uid != os.getuid():
    sys.exit("ADB server must be owned by the current user")
if os.readlink(f"{proc}/ns/net") != os.readlink("/proc/self/ns/net"):
    sys.exit("ADB server must share the isolated network namespace")
cmd = open(f"{proc}/cmdline", "rb").read().split(b"\0")
if not cmd or os.path.basename(os.fsdecode(cmd[0])) != "adb" or b"fork-server" not in cmd:
    sys.exit("PID is not an ADB server")
listeners = []
with open("/proc/net/tcp", encoding="ascii") as f:
    next(f)
    for line in f:
        fields = line.split()
        addr, raw_port = fields[1].split(":")
        if int(raw_port, 16) == port and fields[3] == "0A":
            listeners.append((addr, fields[9]))
with open("/proc/net/tcp6", encoding="ascii") as f:
    next(f)
    for line in f:
        fields = line.split()
        if int(fields[1].split(":")[1], 16) == port and fields[3] == "0A":
            sys.exit("Unexpected IPv6 ADB listener")
if len(listeners) != 1 or listeners[0][0] != "0100007F":
    sys.exit("Private ADB server must listen only on IPv4 loopback")
fds = set()
for name in os.listdir(f"{proc}/fd"):
    try:
        fds.add(os.readlink(f"{proc}/fd/{name}"))
    except FileNotFoundError:
        pass
if f"socket:[{listeners[0][1]}]" not in fds:
    sys.exit("ADB server PID does not own the listening socket")
