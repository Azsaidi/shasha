#!/usr/bin/env python3
"""Serves a folder over http with byte ranges (as IPTV servers do), so VLC can seek.

python3 serve.py <folder> <port> [--no-range]
--no-range answers like python's plain http.server (whole file, no Accept-Ranges): VLC then
can't seek, like some IPTV servers.
"""
import http.server
import os
import re
import sys

ROOT, PORT = sys.argv[1], int(sys.argv[2])
RANGES = "--no-range" not in sys.argv


class Handler(http.server.SimpleHTTPRequestHandler):
    def __init__(self, *a, **k):
        super().__init__(*a, directory=ROOT, **k)

    def send_head(self):
        if not RANGES:
            return super().send_head()
        path = self.translate_path(self.path)
        if not os.path.isfile(path):
            return super().send_head()
        size = os.path.getsize(path)
        f = open(path, "rb")
        m = re.match(r"bytes=(\d*)-(\d*)", self.headers.get("Range", ""))
        if m and (m.group(1) or m.group(2)):
            if m.group(1):
                start = int(m.group(1))
                end = int(m.group(2)) if m.group(2) else size - 1
            else:
                start, end = size - int(m.group(2)), size - 1
            end = min(end, size - 1)
            if start >= size:
                f.close()
                self.send_response(416)
                self.send_header("Content-Range", f"bytes */{size}")
                self.end_headers()
                return None
            self.send_response(206)
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        else:
            start, end = 0, size - 1
            self.send_response(200)
        f.seek(start)
        self.remaining = end - start + 1
        self.send_header("Content-Type", "video/x-matroska")
        self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(self.remaining))
        self.end_headers()
        return f

    def copyfile(self, source, outputfile):
        if not RANGES:
            return super().copyfile(source, outputfile)
        left = self.remaining
        try:
            while left > 0:
                chunk = source.read(min(65536, left))
                if not chunk:
                    break
                outputfile.write(chunk)
                left -= len(chunk)
        except (BrokenPipeError, ConnectionResetError):
            pass

    def log_message(self, fmt, *args):
        sys.stderr.write("%s %s\n" % (self.headers.get("Range", "-"), fmt % args))


http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler).serve_forever()
