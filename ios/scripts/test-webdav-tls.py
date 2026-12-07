#!/usr/bin/env python3
import argparse
import http.server
import io
import os
import plistlib
import socket
import ssl
import subprocess
import tempfile
import threading
import wave
from pathlib import Path


parser = argparse.ArgumentParser(description="Run built iOS tests against a disposable self-signed WebDAV TLS fixture.")
parser.add_argument("xctestrun", type=Path)
parser.add_argument("simulator")
parser.add_argument("--result-bundle", required=True)
parser.add_argument("--all-tests", action="store_true")
args = parser.parse_args()
addresses = {item[4][0] for item in socket.getaddrinfo("localhost.direct", 443)}
if addresses != {"127.0.0.1"}:
    raise SystemExit("The TLS fixture requires localhost.direct to resolve only to 127.0.0.1.")

audio = io.BytesIO()
with wave.open(audio, "wb") as output:
    output.setnchannels(1)
    output.setsampwidth(2)
    output.setframerate(8000)
    output.writeframes(b"\x00\x00" * 64000)
payload = audio.getvalue()


class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        if self.path == "/downgrade.wav":
            self.send_response(302)
            self.send_header("Location", f"http://localhost:{self.server.server_port}/book.wav")
            self.send_header("Content-Length", "0")
            self.end_headers()
            return
        self.send_response(200)
        self.send_header("Content-Type", "audio/wav")
        self.send_header("Content-Length", str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)

    def log_message(self, *unused):
        pass


with tempfile.TemporaryDirectory(prefix="enve-webdav-tls-") as directory:
    root = Path(directory)
    certificate, key = root / "fixture.pem", root / "fixture.key"
    subprocess.run([
        "openssl", "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
        "-subj", "/CN=localhost.direct", "-keyout", str(key), "-out", str(certificate),
        "-addext", "subjectAltName=DNS:localhost,DNS:localhost.direct",
    ], check=True, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    os.chmod(key, 0o600)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(certificate, key)
    server = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    server.socket = context.wrap_socket(server.socket, server_side=True)
    thread = threading.Thread(target=server.serve_forever, daemon=True)
    thread.start()
    source = args.xctestrun.resolve()
    plan = plistlib.loads(source.read_bytes())

    def configure(value):
        if isinstance(value, dict):
            if "TestBundlePath" in value:
                value.setdefault("EnvironmentVariables", {})["ENVE_WEBDAV_TLS_PORT"] = str(server.server_port)
            return {key: configure(item) for key, item in value.items()}
        if isinstance(value, list):
            return [configure(item) for item in value]
        if isinstance(value, str):
            return value.replace("__TESTROOT__", str(source.parent))
        return value

    configured = root / "TLS.xctestrun"
    configured.write_bytes(plistlib.dumps(configure(plan)))
    command = ["xcodebuild", "test-without-building", "-xctestrun", str(configured),
               "-destination", f"platform=iOS Simulator,id={args.simulator}",
               "-parallel-testing-enabled", "NO", "-collect-test-diagnostics", "never",
               "-resultBundlePath", args.result_bundle, "-quiet"]
    if not args.all_tests:
        command.append("-only-testing:enveTests/WebDAVDownloadTests")
    try:
        result = subprocess.run(command)
    finally:
        server.shutdown()
        server.server_close()
        thread.join()
    raise SystemExit(result.returncode)
