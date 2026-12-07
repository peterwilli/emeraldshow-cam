#!/usr/bin/env python3
"""Read OBS-format MJPEG frames through a temporary USB ADB forward."""
import argparse
import socket
import struct
import subprocess
from pathlib import Path


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--adb", default="adb")
    parser.add_argument("--serial")
    parser.add_argument("--jpeg", type=Path, help="Save the last frame for visual inspection")
    args = parser.parse_args()
    adb = [args.adb] + (["-s", args.serial] if args.serial else [])
    port = int(subprocess.check_output([*adb, "forward", "tcp:0", "tcp:4747"]))
    try:
        with socket.create_connection(("127.0.0.1", port), timeout=10) as client:
            client.sendall(
                f"GET /v5/video/jpg/1280x720/port/{port}/os/Linux/obs/31.0/client/2.5/hdr/0/nonce/5912/".encode()
            )
            previous = -1
            with client.makefile("rb") as stream:
                for index in range(10):
                    header = stream.read(12)
                    if len(header) != 12:
                        raise SystemExit("No complete OBS frame header. Check that EmeraldShow Cam is open.")
                    timestamp, length = struct.unpack(">QI", header)
                    if not (timestamp > previous and 0 < length <= 16 * 1024 * 1024):
                        raise SystemExit("Invalid OBS frame header.")
                    jpeg = stream.read(length)
                    if len(jpeg) != length or not jpeg.startswith(b"\xff\xd8") or not jpeg.endswith(b"\xff\xd9"):
                        raise SystemExit("Invalid JPEG packet.")
                    previous = timestamp
                    print(f"Frame {index + 1}: {length} bytes at {timestamp} μs")
                if args.jpeg:
                    args.jpeg.write_bytes(jpeg)
    finally:
        subprocess.run([*adb, "forward", "--remove", f"tcp:{port}"], check=True)


if __name__ == "__main__":
    main()
