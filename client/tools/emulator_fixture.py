"""Isolated backend for emulator checks. Never points at the home server or its databases."""
import argparse
import json
from pathlib import Path
import shutil
import sys
import threading
import os
import struct
import zlib
from http.server import ThreadingHTTPServer

sys.path.insert(0, str(Path(__file__).resolve().parents[2]))
from backend.server import RequestHandler, list_videos
from backend.catalog_scan import CatalogScanner
from backend.recommendations import WatchStore


def mp4_duration_seconds(path):
    """Movie-header duration of a faststart MP4, like the catalog metadata a real library supplies."""
    with open(path, "rb") as handle:
        data = handle.read(4 * 1024 * 1024)
    index = data.find(b"mvhd")
    if index < 0:
        raise ValueError(f"No mvhd header near the start of {path}; prepare it as faststart")
    if data[index + 4] == 1:
        timescale, duration = struct.unpack(">IQ", data[index + 24:index + 36])
    else:
        timescale, duration = struct.unpack(">II", data[index + 16:index + 24])
    return round(duration / timescale, 3)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--sample", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--port", type=int, default=8765)
    parser.add_argument("--items", type=int, default=2, help="2-24 catalog entries for scrolling checks")
    parser.add_argument("--posters", action="store_true", help="Generate deterministic PNG fixture artwork")
    parser.add_argument("--short-sample", type=Path,
                        help="Optional clip under five minutes, added last as ids 'short' and 'short-2' "
                             "for restart and Shorts checks")
    args = parser.parse_args()
    root = args.output.resolve()
    root.mkdir(parents=True, exist_ok=True)
    media = root / "media"
    catalog = root / "catalog.json"
    for category in ("Songs", "Stories"):
        folder = media / category
        folder.mkdir(parents=True, exist_ok=True)
        target = folder / "sample.mp4"
        if not target.exists():
            shutil.copyfile(args.sample, target)
    entries = []
    for index in range(max(2, min(24, args.items))):
        category = "Songs" if index % 2 == 0 else "Stories"
        target = media / category / ("sample.mp4" if index < 2 else f"sample-{index:02d}.mp4")
        if not target.exists():
            os.link(media / category / "sample.mp4", target)  # Read-only test bytes shared inside the fixture.
        entries.append({"file": target.relative_to(media).as_posix(),
                        "id": ("song", "story")[index] if index < 2 else f"video-{index:02d}",
                        "title": ("Song Alpha", "Story Beta")[index] if index < 2 else f"Family clip {index:02d}",
                        "duration": 0})
        if args.posters:
            # Synthetic fixture artwork exercises fetching/caching, without decoding frames in the UI.
            width, height = 640, 360
            def chunk(kind, data):
                return struct.pack(">I", len(data)) + kind + data + struct.pack(">I", zlib.crc32(kind + data))
            rows = bytearray()
            for y in range(height):
                rows.append(0)
                for x in range(width):
                    triangle = 270 < x < 390 and abs(y - 180) < (390 - x) * .65
                    rows.extend((245, 245, 245) if triangle else
                                ((35 + index * 17 + x // 5) % 190, 40 + y // 4, 75 + x // 6))
            target.with_suffix(".png").write_bytes(b"\x89PNG\r\n\x1a\n" +
                chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 2, 0, 0, 0)) +
                chunk(b"IDAT", zlib.compress(rows)) + chunk(b"IEND", b""))
    if args.short_sample:
        short_duration = mp4_duration_seconds(args.short_sample)
        first = media / "Songs" / "short-clip.mp4"
        if not first.exists():
            shutil.copyfile(args.short_sample, first)
        for name, video_id, title in (("short-clip.mp4", "short", "Short Clip"),
                                      ("short-clip-2.mp4", "short-2", "Short Clip 2")):
            target = media / "Songs" / name
            if not target.exists():
                os.link(first, target)
            entries.append({"file": target.relative_to(media).as_posix(), "id": video_id,
                            "title": title, "duration": short_duration})
    catalog.write_text(json.dumps(entries), encoding="utf-8")
    store = WatchStore(root / "watch.sqlite3")
    scanner = CatalogScanner(store, lambda: list_videos(media, catalog))
    scanner.scan_once()
    state = {"offline": False, "dropWatchResponses": 0, "events": []}
    lock = threading.Lock()

    class Handler(RequestHandler):
        def log_message(self, *_):
            pass

        def do_GET(self):
            if self.path == "/__test/state":
                with lock:
                    data = {**state, "history": {device: store.history(device) for device in
                            {event["device"] for event in state["events"]}}}
                self.send_json(data)
                return
            if state["offline"]:
                self.send_json({"error": "Fixture offline"}, 503)
                return
            super().do_GET()

        def do_POST(self):
            if self.path == "/__test/control":
                payload = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                with lock:
                    for key in ("offline", "dropWatchResponses"):
                        if key in payload:
                            state[key] = payload[key]
                self.send_json({"ok": True})
                if payload.get("shutdown") is True:
                    threading.Thread(target=self.server.shutdown, daemon=True).start()
                return
            if state["offline"]:
                self.send_json({"error": "Fixture offline"}, 503)
                return
            super().do_POST()

        def send_json(self, value, status=200):
            if self.path == "/api/watch" and status == 200:
                with lock:
                    state["events"].append({"device": self.device_id(), "result": value})
                    if state["dropWatchResponses"] > 0:
                        state["dropWatchResponses"] -= 1
                        self.close_connection = True
                        return  # Stored by the backend, but response lost: client must retry safely.
            super().send_json(value, status)

    Handler.media_dir = media
    Handler.catalog_path = catalog
    Handler.store = store
    Handler.scanner = scanner
    server = ThreadingHTTPServer(("127.0.0.1", args.port), Handler)
    print(f"Fixture listening on 127.0.0.1:{args.port}; output={root}", flush=True)
    try:
        server.serve_forever()
    finally:
        server.server_close()
        scanner.close()


if __name__ == "__main__":
    main()
