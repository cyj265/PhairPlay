#!/usr/bin/env python3
"""DLNA / UPnP protocol fixture for PhairPlay v1.1.x (L1 automated_fixture).

Reproduces the P1 DLNA switch / race / storm checks against a live receiver
without any third-party Python packages:

    python3 tools/dlna_probe.py --host 192.168.10.2
    python3 tools/dlna_probe.py --host 192.168.10.2 --location http://192.168.10.2:8899/upnp/dev/uuid:.../desc

The fixture uses SSDP M-SEARCH to discover the device's LOCATION (or accepts
--location), then exercises descriptor, SCPD, DIAL, SOAP, GENA and concurrent
burst paths. It never plays real media: SetAVTransportURI uses a dark port on
the probe host, and Stop is always sent at the end.

Exit code 0 = all checks passed, 1 = at least one check failed.
"""

import argparse
import concurrent.futures
import socket
import sys
import threading
import urllib.parse

SSDP_ADDR = ("239.255.255.250", 1900)
SOAP_ENV = (
    '<?xml version="1.0" encoding="utf-8"?>'
    '<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
    's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">'
    '<s:Body><u:{action} xmlns:u="urn:schemas-upnp-org:service:{service}:1">'
    '{params}</u:{action}></s:Body></s:Envelope>'
)


class Runner:
    def __init__(self, host, port, timeout):
        self.host = host
        self.port = port
        self.timeout = timeout
        self.passed = 0
        self.failed = 0
        self.total = 0

    def check(self, cid, desc, ok, detail=""):
        self.total += 1
        status = "PASS" if ok else "FAIL"
        if ok:
            self.passed += 1
        else:
            self.failed += 1
        suffix = f" ({detail})" if detail else ""
        print(f"  [{status}] {cid} {desc}{suffix}", flush=True)

    def request(self, method, path, headers=None, body=b"", timeout=None):
        hdrs = {
            "Host": f"{self.host}:{self.port}",
            "Connection": "close",
        }
        if headers:
            hdrs.update(headers)
        if isinstance(body, str):
            body = body.encode("utf-8")
        if body and "Content-Length" not in hdrs:
            hdrs["Content-Length"] = str(len(body))
        head = f"{method} {path} HTTP/1.1\r\n"
        head += "".join(f"{k}: {v}\r\n" for k, v in hdrs.items()) + "\r\n"
        with socket.create_connection((self.host, self.port), timeout or self.timeout) as s:
            s.settimeout(timeout or self.timeout)
            s.sendall(head.encode("utf-8") + body)
            chunks = []
            while True:
                data = s.recv(65536)
                if not data:
                    break
                chunks.append(data)
        raw = b"".join(chunks)
        if b"\r\n\r\n" not in raw:
            return 0, {}, b""
        head_bytes, payload = raw.split(b"\r\n\r\n", 1)
        lines = head_bytes.decode("iso-8859-1").split("\r\n")
        parts = lines[0].split(" ")
        status = int(parts[1]) if len(parts) > 1 and parts[1].isdigit() else 0
        resp_headers = {}
        for line in lines[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                resp_headers[k.strip().lower()] = v.strip()
        return status, resp_headers, payload

    def soap(self, base, service, action, params=""):
        body = SOAP_ENV.format(action=action, service=service, params=params)
        return self.request(
            "POST",
            f"{base}/svc/upnp-org/{service}/action",
            {
                "Content-Type": 'text/xml; charset="utf-8"',
                "SOAPACTION": f'"urn:schemas-upnp-org:service:{service}:1#{action}"',
            },
            body,
        )

    def subscribe(self, base, service, callback=None, sid=None, timeout_hdr=None):
        hdrs = {"NT": "upnp:event"}
        if callback:
            hdrs["CALLBACK"] = f"<{callback}>"
        if sid:
            hdrs["SID"] = sid
        if timeout_hdr:
            hdrs["TIMEOUT"] = timeout_hdr
        return self.request("SUBSCRIBE", f"{base}/svc/upnp-org/{service}/event", hdrs)

    def unsubscribe(self, base, service, sid):
        return self.request(
            "UNSUBSCRIBE", f"{base}/svc/upnp-org/{service}/event", {"SID": sid}
        )


def multicast_source_ip(host):
    """Local IPv4 that reaches [host]; pins IP_MULTICAST_IF so a VPN/TUN (utun/Clash) default route
    with a lower metric cannot swallow the M-SEARCH before it reaches the LAN."""
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect((host, 1900))
            ip = s.getsockname()[0]
            return "" if ip.startswith("127.") else ip
    except OSError:
        return ""


def ssdp_discover(host, timeout=1.5):
    msg = (
        "M-SEARCH * HTTP/1.1\r\n"
        "HOST: 239.255.255.250:1900\r\n"
        'MAN: "ssdp:discover"\r\n'
        "MX: 1\r\n"
        "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
    ).encode("utf-8")
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    src = multicast_source_ip(host)
    if src:
        sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(src))
    sock.settimeout(timeout)
    sock.bind(("", 0))
    locations = []
    try:
        sock.sendto(msg, SSDP_ADDR)
        end = threading.Timer(timeout, sock.close)
        end.start()
        while True:
            try:
                data, _ = sock.recvfrom(4096)
            except (OSError, TimeoutError):
                break
            for line in data.decode("utf-8", "replace").split("\r\n"):
                if line.lower().startswith("location:"):
                    loc = line.split(":", 1)[1].strip()
                    if host in loc and loc not in locations:
                        locations.append(loc)
    finally:
        end.cancel()
        try:
            sock.close()
        except OSError:
            pass
    return locations


def dark_media_url(host):
    """A syntactically valid, non-loopback URL on an unused port (no playback)."""
    return f"http://{host}:9/probe.mp4"


def local_lan_ip():
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("8.8.8.8", 80))
            return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"


def main():
    ap = argparse.ArgumentParser(description="PhairPlay DLNA protocol fixture (27 checks)")
    ap.add_argument("--host", default="127.0.0.1", help="receiver IPv4 address")
    ap.add_argument("--port", type=int, default=8899, help="DLNA HTTP port (default 8899)")
    ap.add_argument("--location", default="", help="device descriptor URL; skips SSDP discovery")
    ap.add_argument("--timeout", type=float, default=3.0, help="per-request timeout (seconds)")
    ap.add_argument("--media-url", default="", help="override URL for SetAVTransportURI")
    args = ap.parse_args()

    r = Runner(args.host, args.port, args.timeout)
    media_url = args.media_url or dark_media_url(local_lan_ip())

    print(f"== PhairPlay DLNA fixture ({args.host}:{args.port}) ==", flush=True)
    print("== Discovery and descriptor ==", flush=True)

    if args.location:
        location = args.location
        r.check("D01", "LOCATION supplied", True, location)
    else:
        locs = ssdp_discover(args.host)
        location = locs[0] if locs else ""
        r.check("D01", "SSDP M-SEARCH returns LOCATION", bool(location), location or "none")

    parsed = urllib.parse.urlparse(location)
    # The receiver falls back to another HTTP port when 8899 is occupied and re-advertises
    # the new port in LOCATION. Follow LOCATION instead of assuming the default port.
    if parsed.port and parsed.port != r.port:
        print(f"  [INFO] LOCATION port {parsed.port} differs from {args.port}; switching", flush=True)
        r = Runner(args.host, parsed.port, args.timeout)
    base = parsed.path.rsplit("/desc", 1)[0] if parsed.path.endswith("/desc") else "/upnp/dev/desc"
    desc_path = parsed.path if parsed.path.endswith("/desc") else base + "/desc"

    st, _, body = r.request("GET", desc_path)
    r.check("D02", "GET device descriptor -> 200", st == 200, f"status={st}")
    text = body.decode("utf-8", "replace")
    r.check(
        "D03",
        "descriptor declares UPnP 1.0 root and three services",
        "urn:schemas-upnp-org:device-1-0" in text
        and all(s in text for s in ("AVTransport", "RenderingControl", "ConnectionManager")),
    )
    r.check("D04", "descriptor presentationURL points to /debug", "/debug" in text)
    st, _, _ = r.request("GET", "/debug")
    r.check("D05", "GET /debug -> 200", st == 200, f"status={st}")
    st, _, _ = r.request("GET", "/upnp/dev/no-such-device/desc")
    r.check("D06", "GET unknown descriptor -> 404", st == 404, f"status={st}")

    print("== SCPD and DIAL ==", flush=True)
    for cid, svc in (("S01", "AVTransport"), ("S02", "RenderingControl"), ("S03", "ConnectionManager")):
        st, _, scpd = r.request("GET", f"{base}/svc/upnp-org/{svc}/desc")
        r.check(cid, f"GET {svc} SCPD -> 200", st == 200 and b"<scpd" in scpd, f"status={st}")
    st, _, _ = r.request("GET", "/dial")
    r.check("S04", "GET /dial app list -> 200", st == 200, f"status={st}")
    st, _, _ = r.request("GET", "/dial/NotARealApp")
    r.check("S05", "GET /dial/NotARealApp -> 404", st == 404, f"status={st}")

    print("== SOAP actions ==", flush=True)
    soap_cases = [
        ("A01", "AVTransport", "GetTransportInfo", ""),
        ("A02", "AVTransport", "GetMediaInfo", ""),
        ("A03", "AVTransport", "GetPositionInfo", ""),
        ("A04", "RenderingControl", "GetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel>"),
        ("A05", "RenderingControl", "SetVolume", "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>25</DesiredVolume>"),
        ("A06", "ConnectionManager", "GetProtocolInfo", ""),
    ]
    for cid, svc, action, params in soap_cases:
        st, _, resp = r.soap(base, svc, action, params)
        r.check(cid, f"SOAP {svc}/{action} -> 200", st == 200, f"status={st}")

    st, _, _ = r.soap(base, "AVTransport", "SetAVTransportURI", f"<CurrentURI>{media_url}</CurrentURI>")
    r.check("A07", "SetAVTransportURI with allowed URL -> 200", st == 200, f"status={st}")
    st, _, fault_body = r.soap(base, "AVTransport", "SetAVTransportURI", "<CurrentURI>http://127.0.0.1:8899/evil.mp4</CurrentURI>")
    # UPnP faults may be carried as HTTP 500 or 501 depending on the action path;
    # both are valid rejections when accompanied by a SOAP UPnPError body.
    r.check("A08", "SetAVTransportURI loopback URL refused", st in (500, 501) and b"UPnPError" in fault_body, f"status={st}")
    for cid, action in (("A09", "Play"), ("A10", "Pause"), ("A11", "Stop")):
        st, _, _ = r.soap(base, "AVTransport", action, "<InstanceID>0</InstanceID>")
        r.check(cid, f"SOAP AVTransport/{action} -> 200", st == 200, f"status={st}")

    print("== GENA subscriptions ==", flush=True)
    services = ("AVTransport", "RenderingControl", "ConnectionManager")
    sids = {}
    cb = f"http://{local_lan_ip()}:12345/gena"
    with concurrent.futures.ThreadPoolExecutor(max_workers=3) as pool:
        futs = {svc: pool.submit(r.subscribe, base, svc, cb) for svc in services}
        for svc, fut in futs.items():
            st, hdrs, _ = fut.result()
            sid = hdrs.get("sid", "")
            sids[svc] = sid
    r.check(
        "G01",
        "burst SUBSCRIBE returns 3 distinct SIDs",
        all(sids.values()) and len(set(sids.values())) == 3,
        ",".join(sids.values()),
    )

    st, hdrs, _ = r.subscribe(base, "AVTransport", sid=sids.get("AVTransport", "uuid:missing"))
    r.check("G02", "SUBSCRIBE renewal keeps same SID", st == 200 and hdrs.get("sid") == sids.get("AVTransport"), f"status={st}")

    st, _, _ = r.unsubscribe(base, "AVTransport", "uuid:foreign-sid")
    st2, hdrs2, _ = r.subscribe(base, "AVTransport", sid=sids.get("AVTransport", "uuid:missing"))
    r.check("G03", "foreign SID UNSUBSCRIBE does not tear down live SID", st == 200 and st2 == 200 and hdrs2.get("sid") == sids.get("AVTransport"))

    st, _, _ = r.subscribe(base, "AVTransport", callback="http://127.0.0.1:12345/gena")
    r.check("G04", "loopback CALLBACK refused with 412", st == 412, f"status={st}")

    st, _, _ = r.unsubscribe(base, "AVTransport", sids.get("AVTransport", ""))
    r.check("G05", "matching SID UNSUBSCRIBE -> 200", st == 200, f"status={st}")

    print("== Burst and reconnect stress ==", flush=True)
    urls = [
        desc_path,
        f"{base}/svc/upnp-org/AVTransport/desc",
        f"{base}/svc/upnp-org/RenderingControl/desc",
        f"{base}/svc/upnp-org/ConnectionManager/desc",
        "/debug",
        "/dial",
    ]

    def burst(_):
        return r.request("GET", urls[_ % len(urls)], timeout=5.0)[0]

    with concurrent.futures.ThreadPoolExecutor(max_workers=8) as pool:
        statuses = list(pool.map(burst, range(16)))
    r.check("R01", "16 concurrent mixed GETs without 5xx/timeouts", all(200 <= s < 500 for s in statuses), str(statuses))

    print(f"\nResult: {r.passed}/{r.total} passed, {r.failed} failure(s)")
    return 0 if r.failed == 0 else 1


if __name__ == "__main__":
    sys.exit(main())
