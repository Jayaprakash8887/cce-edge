#!/usr/bin/env python3
"""Stub service behind one facility's ONIX, for the step 0 trial.

It stands in for whatever the ONIX receiver modules route to: the HMIS's Beckn endpoint
(/beckn/<action>), the HMIS's Sygnal endpoint (/hmis/<action>) and the edge's Sygnal listener
(/edge/<action>). It records every request and answers it with a Beckn Ack.

    POST <any path>     record it, answer 200 {"message": {"status": "ACK", "messageId": ...}}
    GET  /_records      every recorded request, oldest first
    DELETE /_records    forget them

A record holds the path, the time, the names of the headers (not their values) and the body.
Standard library only. Configuration: STUB_NAME (for the log), STUB_PORT (default 9000).
"""
import json
import os
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

NAME = os.environ.get("STUB_NAME", "stub")
PORT = int(os.environ.get("STUB_PORT", "9000"))

_records = []
_lock = threading.Lock()


class Handler(BaseHTTPRequestHandler):
    def _answer(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)

    def do_GET(self):
        if self.path == "/_records":
            with _lock:
                self._answer(200, list(_records))
        elif self.path == "/_health":
            self._answer(200, {"status": "UP"})
        else:
            self._answer(404, {"error": "not found"})

    def do_DELETE(self):
        if self.path == "/_records":
            with _lock:
                _records.clear()
            self._answer(200, {"cleared": True})
        else:
            self._answer(404, {"error": "not found"})

    def do_POST(self):
        raw = self.rfile.read(int(self.headers.get("Content-Length") or 0))
        try:
            body = json.loads(raw or b"null")
        except ValueError:
            body = {"unparsed": raw.decode(errors="replace")}
        message_id = ((body or {}).get("context") or {}).get("messageId") if isinstance(body, dict) else None
        with _lock:
            _records.append({
                "path": self.path,
                "receivedAt": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
                "headerNames": sorted(self.headers.keys()),
                "body": body,
            })
        self._answer(200, {"message": {"status": "ACK", "messageId": message_id}})

    def log_message(self, fmt, *args):
        print(f"[{NAME}] {self.address_string()} {fmt % args}", flush=True)


if __name__ == "__main__":
    print(f"[{NAME}] listening on :{PORT}", flush=True)
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
