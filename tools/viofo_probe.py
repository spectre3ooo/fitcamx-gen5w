#!/usr/bin/env python3
"""Capture Novatek CGI responses from a VIOFO (or FITCAMX) dashcam.

Join the camera's Wi-Fi from a laptop, then run:

    python3 tools/viofo_probe.py                 # read-only queries
    python3 tools/viofo_probe.py --file-list     # also list the SD card (pauses recording)

Responses are printed and saved to viofo_probe_<timestamp>.txt so they can be
used to verify the VIOFO_A129 assumptions in CameraProfile.java (cmd=2002
resolution indices, live-view URL, SD card paths, lock behaviour).

Only status queries are sent by default. --file-list switches the camera to
playback mode (cmd=3001&par=2), which stops loop recording; the script switches
back to video mode and restarts recording afterwards.
"""
import argparse
import datetime
import sys
import urllib.request

READ_ONLY = [
    ("3016", None, "heartbeat"),
    ("3012", None, "firmware version"),
    ("3014", None, "current state of all settings"),
    ("3030", None, "settings menu / option list (may be unsupported)"),
    ("3029", None, "Wi-Fi SSID/password"),
    ("3024", None, "SD card status"),
    ("3017", None, "SD card free space"),
    ("2016", None, "recording elapsed seconds"),
    ("2019", None, "live-view URL"),
]


def get(base, cmd, par=None, timeout=5.0):
    url = f"{base}/?custom=1&cmd={cmd}"
    if par is not None:
        url += f"&par={par}"
    try:
        with urllib.request.urlopen(url, timeout=timeout) as resp:
            return url, resp.read().decode("utf-8", "replace")
    except Exception as exc:  # report and keep going
        return url, f"ERROR: {exc}"


def main():
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--ip", default="192.168.1.254")
    ap.add_argument("--file-list", action="store_true",
                    help="enter playback mode and dump cmd=3015 (stops recording while listing)")
    args = ap.parse_args()

    base = f"http://{args.ip}"
    out = []

    def run(cmd, par, label):
        url, body = get(base, cmd, par, timeout=15.0 if cmd == "3015" else 5.0)
        block = f"### cmd={cmd}{'' if par is None else '&par=' + par}  ({label})\n{url}\n{body.strip()}\n"
        print(block)
        out.append(block)

    for cmd, par, label in READ_ONLY:
        run(cmd, par, label)

    if args.file_list:
        run("3001", "2", "enter playback mode")
        run("3015", None, "SD card file list")
        run("3001", "1", "back to video mode")
        run("2001", "1", "restart recording")

    stamp = datetime.datetime.now().strftime("%Y%m%d_%H%M%S")
    path = f"viofo_probe_{stamp}.txt"
    with open(path, "w", encoding="utf-8") as fh:
        fh.write("\n".join(out))
    print(f"Saved {path}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
