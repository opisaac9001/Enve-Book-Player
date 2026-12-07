#!/usr/bin/env python3
import argparse
import http.server
import io
import re
import ssl
import subprocess
import tempfile
import threading
import wave
from pathlib import Path


parser = argparse.ArgumentParser(description="Run WebDAV device tests against a disposable TLS fixture.")
parser.add_argument("serial")
args = parser.parse_args()
adb = ["adb", "-s", args.serial]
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
            self.send_header("Location", f"http://localhost:{plain.server_port}/book.wav")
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
    key.chmod(0o600)
    context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    context.load_cert_chain(certificate, key)
    plain = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    tls = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Handler)
    tls.socket = context.wrap_socket(tls.socket, server_side=True)
    servers = [plain, tls]
    threads = [threading.Thread(target=server.serve_forever, daemon=True) for server in servers]
    for thread in threads:
        thread.start()
    forwarded = []
    try:
        for server in servers:
            port = f"tcp:{server.server_port}"
            subprocess.run(adb + ["reverse", port, port], check=True, stdout=subprocess.DEVNULL)
            forwarded.append(port)
        result = subprocess.run(adb + [
            "shell", "am", "instrument", "-w", "-r", "-e", "class", "com.enve.app.data.offline.WebDavDownloadTest",
            "-e", "webdav_tls_port", str(tls.server_port),
            "com.enve.app.debug.test/androidx.test.runner.AndroidJUnitRunner",
        ], capture_output=True, text=True)
        print(result.stdout, end="")
        print(result.stderr, end="")
    finally:
        for port in forwarded:
            subprocess.run(adb + ["reverse", "--remove", port], check=False)
        for server in servers:
            server.shutdown()
            server.server_close()
        for thread in threads:
            thread.join()
    raise SystemExit(0 if result.returncode == 0 and re.search(r"OK \(6 tests\)", result.stdout) else 1)
