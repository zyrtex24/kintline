#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
# Copyright 2026 Poelys
"""
Developer tool for Kintline: talk to the engine and drive the phone through adb.

  tools/kintline.py status                 engine log tail
  tools/kintline.py on | off | reload      shift on (reload config), off (pause), re-read config
  tools/kintline.py quit | restore         stop the engine (animated / instantly)
  tools/kintline.py action NAME            back, home, recents, notifications, quicksettings, screenshot, lock
  tools/kintline.py record SECONDS [OUT]   film the panel, strip included, then pull the MP4
  tools/kintline.py tap X Y                real touch through the touchscreen driver (panel pixels, upright)
  tools/kintline.py hold X Y MS            touch and hold
  tools/kintline.py swipe X1 Y1 X2 Y2 MS   touch, move, lift

Touches are written to the touchscreen's input device, so they take exactly the path a finger
does: the strip, the engine's edge handling and Android all see them as real touches.
Needs adb, a phone with Kintline installed and the engine running.
"""
import os
import socket
import struct
import subprocess
import sys
import tempfile
import time

PKG = "com.poelys.kintline"
CONF = f"/sdcard/Android/data/{PKG}/files/kintline.conf"
PORT = 47474


def adb(*args, input=None, check=True):
    return subprocess.run(["adb", *args], input=input, capture_output=True, check=check).stdout


def shell(cmd):
    return adb("shell", cmd).decode(errors="replace")


def conf():
    out = {}
    for line in shell(f"cat {CONF}").splitlines():
        if "=" in line and not line.startswith("#"):
            k, v = line.split("=", 1)
            out[k.strip()] = v.strip()
    return out


def send(*messages, linger=0.4):
    """Forwards the engine's abstract Unix socket, authenticates, and sends messages."""
    settings = conf()
    token = settings.get("token", "")
    port = int(settings.get("port", PORT))
    if not token:
        sys.exit("no token: open the Kintline app once")
    socket_name = f"kintline_{port}"
    adb("forward", f"tcp:{PORT}", f"localabstract:{socket_name}")
    s = socket.create_connection(("127.0.0.1", PORT), timeout=3)
    tok = token.encode()
    data = b"H" + struct.pack(">H", len(tok)) + tok
    for m in messages:
        if isinstance(m, tuple):  # (type, utf string)
            b = m[1].encode()
            data += m[0] + struct.pack(">H", len(b)) + b
        else:
            data += m
    s.sendall(data)
    time.sleep(linger)
    s.close()


def action(name):
    send((b"A", name))


# ---------------------------------------------------------------- touches

EV_SYN, EV_KEY, EV_ABS = 0, 1, 3
SYN_REPORT, BTN_TOUCH = 0, 0x14A
ABS_MT_SLOT, ABS_MT_TOUCH_MAJOR, ABS_MT_TOUCH_MINOR = 0x2F, 0x30, 0x31
ABS_MT_POSITION_X, ABS_MT_POSITION_Y, ABS_MT_TRACKING_ID = 0x35, 0x36, 0x39
FRAME_EVENTS = 8  # every frame padded to the same size, so the phone can play them with dd


def touchscreen():
    """(device node, max x, max y) of the direct-touch screen."""
    out = shell("getevent -p")
    dev, best = None, None
    for block in out.split("add device")[1:]:
        lines = block.splitlines()
        node = lines[0].split(":", 1)[1].strip()
        if "INPUT_PROP_DIRECT" not in block or " 0035 " not in block.replace("0035  :", " 0035 "):
            continue
        name = next((l.split('"')[1] for l in lines if "name:" in l), "")
        if any(w in name.lower() for w in ("pen", "stylus", "wacom")):
            continue
        mx = my = 4095
        for l in lines:
            l = l.strip()
            if l.startswith("0035") or " 0035 " in l:
                mx = int(l.split("max")[1].split(",")[0])
            if l.startswith("0036") or " 0036 " in l:
                my = int(l.split("max")[1].split(",")[0])
        dev = (node, mx, my)
        if "touch" in name.lower():
            best = dev
    return best or dev


def panel_size():
    out = shell("wm size")
    phys = [l for l in out.splitlines() if l.startswith("Physical size")][0]
    w, h = phys.split(":")[1].strip().split("x")
    return int(w), int(h)


def ev(t, c, v):
    return struct.pack("<qqHHi", 0, 0, t, c, v)


def frame(events):
    pad = [ev(EV_ABS, ABS_MT_SLOT, 0)] * (FRAME_EVENTS - len(events) - 1)
    return b"".join(pad + events + [ev(EV_SYN, SYN_REPORT, 0)])


def gesture(points, step_ms=12):
    """points: [(x, y), ...] in upright panel pixels; first is the touch-down, last the lift."""
    node, mx, my = touchscreen()
    pw, ph = panel_size()
    to = lambda x, y: (round(x * mx / pw), round(y * my / ph))
    x0, y0 = to(*points[0])
    frames = [frame([ev(EV_ABS, ABS_MT_TRACKING_ID, 4242), ev(EV_ABS, ABS_MT_POSITION_X, x0),
                     ev(EV_ABS, ABS_MT_POSITION_Y, y0), ev(EV_ABS, ABS_MT_TOUCH_MAJOR, 12),
                     ev(EV_ABS, ABS_MT_TOUCH_MINOR, 10), ev(EV_KEY, BTN_TOUCH, 1)])]
    for p in points[1:]:
        x, y = to(*p)
        frames.append(frame([ev(EV_ABS, ABS_MT_POSITION_X, x), ev(EV_ABS, ABS_MT_POSITION_Y, y)]))
    frames.append(frame([ev(EV_ABS, ABS_MT_TRACKING_ID, -1), ev(EV_KEY, BTN_TOUCH, 0)]))
    blob = b"".join(frames)
    size = len(frames[0])
    with tempfile.NamedTemporaryFile(delete=False) as f:
        f.write(blob)
    adb("push", f.name, "/data/local/tmp/kl-touch.bin")
    os.unlink(f.name)
    script = (f"i=0; while [ $i -lt {len(frames)} ]; do "
              f"dd if=/data/local/tmp/kl-touch.bin of={node} bs={size} skip=$i count=1 2>/dev/null; "
              f"sleep {step_ms / 1000:.3f}; i=$((i+1)); done; rm /data/local/tmp/kl-touch.bin")
    shell(script)


def main(argv):
    if not argv:
        sys.exit(__doc__)
    cmd, args = argv[0], argv[1:]
    if cmd == "status":
        print(shell("tail -20 /data/local/tmp/kintline-engine.log"))
    elif cmd in ("on", "reload"):
        send(b"R")
    elif cmd == "off":
        send(b"P")
    elif cmd == "quit":
        send(b"Q", linger=1.5)
    elif cmd == "restore":
        send(b"X", linger=1.0)
    elif cmd == "action":
        action(args[0])
    elif cmd == "record":
        secs, out = int(args[0]), (args[1] if len(args) > 1 else "kintline-demo.mp4")
        action(f"record:{secs}")
        time.sleep(secs + 2)
        adb("pull", "/data/local/tmp/kintline-demo.mp4", out)
        print(out)
    elif cmd == "tap":
        x, y = map(float, args[:2])
        gesture([(x, y), (x, y)], step_ms=40)
    elif cmd == "hold":
        x, y, ms = float(args[0]), float(args[1]), int(args[2])
        n = max(2, ms // 50)
        gesture([(x, y)] * n, step_ms=50)
    elif cmd == "swipe":
        x1, y1, x2, y2, ms = float(args[0]), float(args[1]), float(args[2]), float(args[3]), int(args[4])
        n = max(2, ms // 16)
        pts = [(x1 + (x2 - x1) * i / n, y1 + (y2 - y1) * i / n) for i in range(n + 1)]
        gesture(pts, step_ms=16)
    else:
        sys.exit(__doc__)


if __name__ == "__main__":
    main(sys.argv[1:])
