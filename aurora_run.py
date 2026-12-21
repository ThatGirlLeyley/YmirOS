#!/usr/bin/env python3
"""Run Aurora.firm in the YmirOS QEMU machine and take PNG screenshots.

Usage:
  aurora_run.py --out DIR --time 20 --shots 4,8,12 --keys "4:a"

Paths default to files next to this script. Override them with --qemu,
--firm and --sd, or with the YMIR_QEMU, YMIR_FIRM and YMIR_SD environment
variables. If QEMU needs libraries from a local sysroot, set
YMIR_SYSROOT_LIB to that library folder.

Screenshots use PPM because the QEMU PNG screendump format gives no file here.
"""
import argparse
import os
import re
import socket
import struct
import subprocess
import time
import zlib

ROOT = os.path.dirname(os.path.abspath(__file__))
QEMU = os.environ.get("YMIR_QEMU") or os.path.join(
    ROOT, "ios3ds", "build", "qemu", "b", "qemu-system-arm")


def ppm_to_png(ppm_path, png_path):
    with open(ppm_path, "rb") as f:
        data = f.read()
    # parse P6 header: magic, width height, maxval
    parts = []
    i = 0
    while len(parts) < 4:
        while data[i:i + 1].isspace():
            i += 1
        if data[i:i + 1] == b"#":
            while data[i:i + 1] != b"\n":
                i += 1
            continue
        j = i
        while not data[j:j + 1].isspace():
            j += 1
        parts.append(data[i:j])
        i = j
    i += 1
    assert parts[0] == b"P6", parts[0]
    w, h = int(parts[1]), int(parts[2])
    rgb = data[i:i + w * h * 3]
    raw = b"".join(b"\x00" + rgb[y * w * 3:(y + 1) * w * 3] for y in range(h))

    def chunk(tag, body):
        return struct.pack(">I", len(body)) + tag + body + \
            struct.pack(">I", zlib.crc32(tag + body) & 0xffffffff)

    png = b"\x89PNG\r\n\x1a\n" + \
        chunk(b"IHDR", struct.pack(">IIBBBBB", w, h, 8, 2, 0, 0, 0)) + \
        chunk(b"IDAT", zlib.compress(raw, 6)) + chunk(b"IEND", b"")
    with open(png_path, "wb") as f:
        f.write(png)
    os.remove(ppm_path)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True, help="folder for screenshots and logs")
    ap.add_argument("--qemu", default=QEMU)
    ap.add_argument("--firm", default=os.environ.get("YMIR_FIRM") or
                    os.path.join(ROOT, "aurora", "Aurora.firm"))
    ap.add_argument("--sd", default=os.environ.get("YMIR_SD") or
                    os.path.join(ROOT, "aurora-sd.img"))
    ap.add_argument("--time", type=float, default=10.0)
    ap.add_argument("--shots", default="", help="comma list of seconds, e.g. 4,8")
    ap.add_argument("--keys", default="",
                    help="t:key e.g. 8:ret (held 0.25 s), 8+4:ret for 4 s")
    ap.add_argument("--hmp", default="", help="t=command;t=command")
    ap.add_argument("--trace", default="", help="QEMU -d flags, e.g. unimp")
    a = ap.parse_args()
    out = os.path.abspath(a.out)
    os.makedirs(out, exist_ok=True)
    env = dict(os.environ)
    sys_lib = os.environ.get("YMIR_SYSROOT_LIB")
    if sys_lib:
        env["LD_LIBRARY_PATH"] = sys_lib + ":" + env.get("LD_LIBRARY_PATH", "")
    mon = os.path.join(out, "mon.sock")
    if os.path.exists(mon):
        os.remove(mon)
    cmd = [a.qemu, "-M", "nintendo3ds", "-accel", "tcg,thread=multi",
           "-kernel", a.firm, "-display", "none",
           "-monitor", "unix:%s,server,nowait" % mon, "-serial", "none",
           "-drive", "file=%s,if=sd,format=raw" % a.sd]
    if a.trace:
        cmd += ["-d", a.trace, "-D", os.path.join(out, "trace.log")]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, env=env)
    for _ in range(100):
        if os.path.exists(mon):
            break
        time.sleep(0.1)
    log = open(os.path.join(out, "qemu.log"), "wb")

    def hmp(c):
        s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        s.settimeout(10)
        s.connect(mon)
        time.sleep(0.05)
        try:
            s.recv(65536)
        except socket.timeout:
            pass
        s.sendall((c + "\n").encode())
        time.sleep(0.35)
        data = b""
        try:
            end = time.time() + 10
            while time.time() < end:
                d = s.recv(65536)
                if not d:
                    break
                data += d
                if data.rstrip().endswith(b"(qemu)") or b"\n(qemu)" in data:
                    break
        except socket.timeout:
            pass
        s.close()
        txt = data.decode(errors="replace")
        txt = re.sub(r"\x1b\[[0-9;]*[A-Za-z]", "", txt)
        return txt

    events = []
    for t in filter(None, a.shots.split(",")):
        events.append((float(t), "shot", None))
    for k in filter(None, a.keys.split(",")):
        t, key = k.split(":")
        hold = 0.25
        if "+" in key:
            key, hold = key.split("+")
        events.append((float(t), "key", (key, float(hold))))
    for h in filter(None, a.hmp.split(";")):
        t, c = h.split("=", 1)
        events.append((float(t), "hmp", c))
    events.append((a.time, "quit", None))
    events.sort(key=lambda e: e[0])
    t0 = time.time()
    for t, kind, arg in events:
        dt = t - (time.time() - t0)
        if dt > 0:
            time.sleep(dt)
        if proc.poll() is not None:
            print("[run] QEMU exited early at %.2fs, rc=%s" %
                  (time.time() - t0, proc.returncode))
            break
        if kind == "shot":
            ppm = os.path.join(out, "screen_%05.2fs.ppm" % t)
            png = os.path.join(out, "screen_%05.2fs.png" % t)
            r = hmp("screendump %s" % ppm)
            if os.path.exists(ppm):
                ppm_to_png(ppm, png)
                print("[run] %.2fs shot %s" % (t, os.path.basename(png)))
            else:
                print("[run] %.2fs screendump FAILED: %s" %
                      (t, " ".join(r.split())[-200:]))
        elif kind == "key":
            key, hold = arg
            print("[run] %.2fs key %s hold %.2fs" % (t, key, hold))
            hmp("sendkey %s %d" % (key, int(hold * 1000)))
        elif kind == "hmp":
            r = hmp(arg)
            print("[run] %.2fs hmp %s -> %s" %
                  (t, arg, " ".join(r.split())[-300:]))
            log.write(("HMP %s -> %s\n" % (arg, r)).encode())
    try:
        rest, _ = proc.communicate(timeout=10)
    except subprocess.TimeoutExpired:
        proc.kill()
        rest, _ = proc.communicate()
    log.write(rest)
    log.close()
    print((rest or b"").decode(errors="replace").strip())


if __name__ == "__main__":
    main()
