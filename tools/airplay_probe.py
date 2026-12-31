#!/usr/bin/env python3
"""AirPlay RTSP handshake boundary fixture for PhairPlay v1.1.x (L1 automated_fixture).

Reproduces the P1 AirPlay boundary checks against a live receiver using only the
Python standard library:

    python3 tools/airplay_probe.py --host 192.168.10.2
    python3 tools/airplay_probe.py --host 192.168.10.2 --slow   # also test 15s idle timeout

Covers capability endpoints, parser edge cases, ANNOUNCE/TEARDOWN/play/SSRF
boundaries, single-slot 503 rejection, stalled-request recovery and fast
reconnect churn. It does not decrypt FairPlay or transmit RTP media.

Exit code 0 = all checks passed, 1 = at least one check failed.
"""

import argparse
import socket
import sys
import time

MAX_MESSAGE_BYTES = 65536
READ_TIMEOUT_MS = 15000


class Conn:
    def __init__(self, host, port, timeout=4.0):
        self.sock = socket.create_connection((host, port), timeout=timeout)
        self.sock.settimeout(timeout)
        self.buf = b""

    def send(self, data):
        self.sock.sendall(data)

    def _read_more(self):
        chunk = self.sock.recv(65536)
        if not chunk:
            raise EOFError("connection closed")
        self.buf += chunk

    def read_response(self):
        while b"\r\n\r\n" not in self.buf:
            self._read_more()
        head, self.buf = self.buf.split(b"\r\n\r\n", 1)
        lines = head.decode("iso-8859-1").split("\r\n")
        parts = lines[0].split(" ")
        status = int(parts[1]) if len(parts) > 1 and parts[1].isdigit() else 0
        headers = {}
        for line in lines[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()
        length = int(headers.get("content-length", "0") or "0")
        while len(self.buf) < length:
            self._read_more()
        body, self.buf = self.buf[:length], self.buf[length:]
        return status, headers, body, lines[0]

    def request(self, method, uri, protocol="RTSP/1.0", headers=None, body=b"", cseq=1, raw_head=None):
        hdrs = {"CSeq": str(cseq), "User-Agent": "PhairPlayFixture/1.1"}
        if headers:
            hdrs.update(headers)
        if isinstance(body, str):
            body = body.encode("utf-8")
        if body and "Content-Length" not in hdrs:
            hdrs["Content-Length"] = str(len(body))
        if raw_head is not None:
            head = raw_head
        else:
            head = f"{method} {uri} {protocol}\r\n"
            head += "".join(f"{k}: {v}\r\n" for k, v in hdrs.items()) + "\r\n"
        self.send(head.encode("iso-8859-1") + body)
        return self.read_response()

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass


class Runner:
    def __init__(self, host, port, timeout):
        self.host = host
        self.port = port
        self.timeout = timeout
        self.passed = 0
        self.failed = 0
        self.total = 0

    def open(self, timeout=None):
        return Conn(self.host, self.port, timeout or self.timeout)

    def check(self, cid, desc, ok, detail=""):
        self.total += 1
        status = "PASS" if ok else "FAIL"
        if ok:
            self.passed += 1
        else:
            self.failed += 1
        suffix = f" ({detail})" if detail else ""
        print(f"  [{status}] {cid} {desc}{suffix}", flush=True)

    def single(self, method, uri, protocol="RTSP/1.0", headers=None, body=b""):
        c = self.open()
        try:
            return c.request(method, uri, protocol, headers, body)
        finally:
            c.close()


def main():
    ap = argparse.ArgumentParser(description="PhairPlay AirPlay RTSP fixture (31 checks)")
    ap.add_argument("--host", default="127.0.0.1", help="receiver IPv4 address")
    ap.add_argument("--port", type=int, default=7000, help="AirPlay RTSP port (default 7000)")
    ap.add_argument("--timeout", type=float, default=4.0, help="per-request timeout (seconds)")
    ap.add_argument("--slow", action="store_true", help="include the 15s stall-release check")
    args = ap.parse_args()

    r = Runner(args.host, args.port, args.timeout)
    print(f"== PhairPlay AirPlay RTSP fixture ({args.host}:{args.port}) ==", flush=True)

    print("== Capability endpoints ==", flush=True)
    st, hdrs, _, line = r.single("OPTIONS", "*")
    r.check("A01", "OPTIONS * -> 200 with required verbs", st == 200 and all(
        v in hdrs.get("public", "") for v in ("ANNOUNCE", "SETUP", "RECORD", "TEARDOWN")), line)

    st, hdrs, body, line = r.single("GET", "/info")
    r.check("A02", "GET /info -> 200 binary plist", st == 200
            and "apple-binary-plist" in hdrs.get("content-type", "")
            and body.startswith(b"bplist00"), line)

    for cid, path in (("A03", "/server-info"), ("A04", "/playback-info"), ("A05", "/scrub")):
        st, _, _, line = r.single("GET", path)
        r.check(cid, f"GET {path} -> 200", st == 200, line)

    st, _, _, line = r.single("GET", "/info", protocol="HTTP/1.1")
    r.check("A06", "GET /info HTTP/1.1 -> HTTP/1.1 200", st == 200 and line.startswith("HTTP/1.1"), line)

    c = r.open()
    try:
        st, hdrs, _, line = c.request("GET", "/info", cseq=4242)
        r.check("A07", "RTSP CSeq echoed back", st == 200 and hdrs.get("cseq") == "4242",
                hdrs.get("cseq", "missing"))
    finally:
        c.close()

    print("== Request parsing edges ==", flush=True)
    c = r.open()
    try:
        c.send(b"\r\n\r\nGET /info RTSP/1.0\r\nCSeq: 1\r\n\r\n")
        st, _, _, line = c.read_response()
        r.check("B01", "leading blank lines skipped", st == 200, line)
    finally:
        c.close()

    c = r.open()
    try:
        c.send(b"BADLINE\r\n\r\n")
        c.sock.settimeout(1.0)
        resp = c.sock.recv(256)
        r.check("B02", "malformed request line rejected", resp == b"", repr(resp))
    except (EOFError, OSError, ConnectionError):
        r.check("B02", "malformed request line rejected", True, "connection closed")
    finally:
        c.close()

    st, _, _, line = r.single("BOGUS", "*")
    r.check("B03", "unknown RTSP method -> 501", st == 501, line)

    st, _, _, line = r.single("GET", "/no-such-path")
    r.check("B04", "unknown GET path -> 501", st == 501, line)

    st, _, _, line = r.single("POST", "/no-such-path")
    r.check("B05", "unknown POST path -> 501", st == 501, line)

    try:
        r.single("GET", "/info", headers={"Content-Length": str(MAX_MESSAGE_BYTES + 4096)})
        r.check("B06", "oversized Content-Length rejected", False, "unexpected response")
    except (EOFError, OSError, ConnectionError):
        r.check("B06", "oversized Content-Length rejected", True, "connection closed")

    c = r.open()
    try:
        c.send(b"GET /info RTSP/1.0\r\nCSeq: 1\r\nContent-Length: 5000\r\n\r\nshort")
    except OSError:
        pass
    c.close()
    # The single-slot activeClient may still be finishing the stalled request for a
    # moment; poll briefly until the slot is released instead of treating a transient
    # 503 as a dead receiver.
    st, line = 0, ""
    for _ in range(15):
        try:
            st, _, _, line = r.single("GET", "/info")
        except (EOFError, OSError, ConnectionError):
            st = 0
        if st == 200:
            break
        time.sleep(0.2)
    r.check("B07", "truncated body does not kill receiver", st == 200, line)

    st, _, _, line = r.single("GET", "/info", headers={"CSeq": "not-a-number"})
    r.check("B08", "non-numeric CSeq does not crash", st == 200, line)

    print("== ANNOUNCE / transport / SSRF boundaries ==", flush=True)
    st, _, _, line = r.single("ANNOUNCE", "*", headers={"Content-Type": "application/sdp"})
    r.check("C01", "ANNOUNCE with empty SDP -> 400", st == 400, line)

    # Minimal *usable* audio SDP: SdpParser requires at least one recognised media section
    # (rtpmap AppleLossless + fmtp ALAC tuning), otherwise ANNOUNCE is correctly rejected.
    minimal_sdp = (
        "v=0\r\no=- 0 0 IN IP4 127.0.0.1\r\ns=probe\r\n"
        "m=audio 0 RTP/AVP 96\r\n"
        "a=rtpmap:96 AppleLossless\r\n"
        "a=fmtp:96 352 0 16 40 10 14 2 255 0 0 44100\r\n"
    )
    st, _, _, line = r.single("ANNOUNCE", "*", headers={"Content-Type": "application/sdp"}, body=minimal_sdp)
    r.check("C02", "ANNOUNCE with minimal SDP -> 200", st == 200, line)

    for cid, method in (("C03", "TEARDOWN"), ("C04", "PAUSE"), ("C05", "FLUSH")):
        st, _, _, line = r.single(method, "*")
        r.check(cid, f"{method} without session -> 200", st == 200, line)

    st, _, _, line = r.single("POST", "/play", body="")
    r.check("C06", "POST /play without Content-Location -> 400", st == 400, line)

    st, _, _, line = r.single("POST", "/play", body="Content-Location: http://127.0.0.1:7000/x\r\n")
    r.check("D01", "POST /play loopback URL refused", st == 400, line)

    st, _, _, line = r.single("POST", "/play", body="Content-Location: file:///etc/passwd\r\n")
    r.check("D02", "POST /play non-HTTP scheme refused", st == 400, line)

    for cid, path in (("D03", "/pair-setup"), ("D04", "/feedback")):
        st, _, _, line = r.single("POST", path, body=b"")
        r.check(cid, f"POST {path} with empty body responds without crash", 100 <= st < 600, line)

    print("== Single-slot, timeout and reconnect ==", flush=True)
    c = r.open()
    try:
        codes = [c.request("GET", "/info", cseq=i)[0] for i in range(1, 7)]
        r.check("E01", "6 sequential requests on one connection", all(x == 200 for x in codes), str(codes))

        c2 = r.open()
        try:
            st2, _, _, line2 = c2.request("GET", "/info", cseq=1)
            r.check("E02", "second connection gets immediate 503", st2 == 503, line2)
        except (EOFError, OSError, ConnectionError) as e:
            r.check("E02", "second connection gets immediate 503", False, repr(e))
        finally:
            c2.close()
    finally:
        c.close()

    st, _, _, line = r.single("GET", "/info")
    r.check("E03", "slot released after active client closes", st == 200, line)

    c = r.open()
    try:
        c.send(b"GET /info RTSP/1.\r\nCSeq: 99\r\n")
        time.sleep(1.5)
        c.send(b"0\r\n\r\n")
        st, _, _, line = c.read_response()
        r.check("E04", "stalled half-request resumes within read timeout", st == 200, line)
    except (EOFError, OSError, ConnectionError) as e:
        r.check("E04", "stalled half-request resumes within read timeout", False, repr(e))
    finally:
        c.close()

    if args.slow:
        silent = r.open()
        time.sleep((READ_TIMEOUT_MS / 1000.0) + 1.0)
        silent.close()
        st, _, _, line = r.single("GET", "/info")
        r.check("E05", "silent slot auto-released after 15s timeout", st == 200, line)
    else:
        c = r.open()
        time.sleep(0.5)
        c.close()
        st, _, _, line = r.single("GET", "/info")
        r.check("E05", "short silent slot released on close", st == 200, line)

    codes = [r.single("GET", "/info")[0] for _ in range(10)]
    r.check("E06", "10 rapid reconnects all succeed", all(x == 200 for x in codes), str(codes))

    print(f"\nResult: {r.passed}/{r.total} passed, {r.failed} failure(s)")
    return 0 if r.failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
