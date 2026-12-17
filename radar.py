#!/usr/bin/env python3
"""
Radar Stampanti — trova e usa le stampanti sulla tua rete Wi-Fi.

Avvio:  python3 radar.py      (si apre il browser su http://127.0.0.1:8631)
Solo libreria standard di Python 3.8+: niente da installare.

Come trova le stampanti:
  1. mDNS / Bonjour (_ipp._tcp, _ipps._tcp, _printer._tcp, _pdl-datastream._tcp)
  2. Scansione della sottorete locale sulle porte 631 (IPP) e 9100 (RAW)
Poi interroga ogni stampante via IPP per modello, stato e livelli inchiostro.
"""

import concurrent.futures as cf
import http.client
import http.server
import ipaddress
import json
import os
import socket
import ssl
import struct
import sys
import threading
import time
import urllib.parse
import webbrowser

PORT = 8631
HERE = os.path.dirname(os.path.abspath(__file__))

# ─────────────────────────────── rete locale ───────────────────────────────


def local_ip():
    """IP di questo computer sulla rete Wi-Fi (nessun pacchetto viene inviato)."""
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("10.255.255.255", 1))
        return s.getsockname()[0]
    except OSError:
        return "127.0.0.1"
    finally:
        s.close()


# ─────────────────────────────── mDNS / Bonjour ───────────────────────────────

SERVICES = ["_ipp._tcp.local", "_ipps._tcp.local", "_printer._tcp.local", "_pdl-datastream._tcp.local"]


def _qname(name):
    out = b""
    for part in name.strip(".").split("."):
        b = part.encode()
        out += bytes([len(b)]) + b
    return out + b"\x00"


def _read_name(data, off):
    labels, jumped, end = [], False, off
    for _ in range(128):
        ln = data[off]
        if ln == 0:
            off += 1
            break
        if ln & 0xC0 == 0xC0:
            ptr = struct.unpack("!H", data[off:off + 2])[0] & 0x3FFF
            if not jumped:
                end = off + 2
            jumped, off = True, ptr
            continue
        labels.append(data[off + 1:off + 1 + ln].decode("utf-8", "replace"))
        off += 1 + ln
    return ".".join(labels), (end if jumped else off)


def _parse_dns(data):
    recs = []
    _, _, qd, an, ns, ar = struct.unpack("!HHHHHH", data[:12])
    off = 12
    for _ in range(qd):
        _, off = _read_name(data, off)
        off += 4
    for _ in range(an + ns + ar):
        name, off = _read_name(data, off)
        rtype, _, _, rdlen = struct.unpack("!HHIH", data[off:off + 10])
        off += 10
        rd = data[off:off + rdlen]
        if rtype == 12:  # PTR
            recs.append(("PTR", name, _read_name(data, off)[0]))
        elif rtype == 33:  # SRV
            port = struct.unpack("!H", rd[4:6])[0]
            recs.append(("SRV", name, (port, _read_name(data, off + 6)[0])))
        elif rtype == 16:  # TXT
            txt, i = {}, 0
            while i < len(rd):
                ln = rd[i]
                kv = rd[i + 1:i + 1 + ln].decode("utf-8", "replace")
                if "=" in kv:
                    k, v = kv.split("=", 1)
                    txt[k.lower()] = v
                i += 1 + ln
            recs.append(("TXT", name, txt))
        elif rtype == 1 and rdlen == 4:  # A
            recs.append(("A", name, socket.inet_ntoa(rd)))
        off += rdlen
    return recs


def mdns_browse(my_ip, timeout=2.5):
    found = {}
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    try:
        sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 255)
        try:
            sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(my_ip))
        except OSError:
            pass
        sock.bind(("", 0))
        q = struct.pack("!HHHHHH", 0, 0, len(SERVICES), 0, 0, 0)
        for s in SERVICES:
            q += _qname(s) + struct.pack("!HH", 12, 0x8001)  # PTR, IN + risposta unicast
        sock.sendto(q, ("224.0.0.251", 5353))
        sock.settimeout(0.3)
        deadline, records = time.time() + timeout, []
        while time.time() < deadline:
            try:
                data, addr = sock.recvfrom(9000)
            except socket.timeout:
                continue
            except OSError:
                break
            try:
                records += [(r, addr[0]) for r in _parse_dns(data)]
            except Exception:
                pass
    except OSError:
        return found
    finally:
        sock.close()

    srv, txt, a = {}, {}, {}
    for (kind, name, val), src in records:
        if kind == "SRV":
            srv[name.lower()] = (val, src)
        elif kind == "TXT":
            txt[name.lower()] = val
        elif kind == "A":
            a[name.lower()] = val
    for (kind, name, inst), src in records:
        if kind != "PTR" or name.lower() not in SERVICES:
            continue
        (port, target), s_src = srv.get(inst.lower(), ((None, ""), src))
        ip = a.get(target.lower(), s_src)
        t = txt.get(inst.lower(), {})
        p = found.setdefault(ip, {"ip": ip, "ports": set(), "services": set()})
        p["name"] = p.get("name") or inst.split("._")[0]
        if t.get("ty"):
            p["model"] = t["ty"]
        if t.get("rp") and name.lower().startswith("_ipp"):
            p["rp"] = t["rp"]
        if t.get("note"):
            p["location"] = t["note"]
        if t.get("adminurl"):
            p["admin"] = t["adminurl"]
        if port:
            p["ports"].add(port)
        p["services"].add(name.split(".")[0].lstrip("_"))
    return found


# ─────────────────────────────── scansione porte ───────────────────────────────


def _open(ip, port, t=0.6):
    try:
        with socket.create_connection((ip, port), timeout=t):
            return True
    except OSError:
        return False


def port_scan(my_ip):
    net = ipaddress.ip_network(my_ip + "/24", strict=False)
    hosts = [str(h) for h in net.hosts() if str(h) != my_ip]
    jobs = [(h, p) for h in hosts for p in (631, 9100)]
    found = {}
    with cf.ThreadPoolExecutor(max_workers=200) as ex:
        for (h, p), ok in zip(jobs, ex.map(lambda j: _open(*j), jobs)):
            if ok:
                found.setdefault(h, {"ip": h, "ports": set(), "services": set()})["ports"].add(p)
    return found


# ─────────────────────────────── protocollo IPP ───────────────────────────────

TEXT_TAGS = {0x41, 0x42, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49}


def _attr(tag, name, value):
    if isinstance(value, int):
        v = struct.pack("!i", value)
    else:
        v = value.encode()
    n = name.encode()
    return bytes([tag]) + struct.pack("!H", len(n)) + n + struct.pack("!H", len(v)) + v


def ipp_request(op, uri, extra=b"", job=b"", body=b""):
    msg = b"\x02\x00" + struct.pack("!HI", op, 1) + b"\x01"
    msg += _attr(0x47, "attributes-charset", "utf-8")
    msg += _attr(0x48, "attributes-natural-language", "it")
    msg += _attr(0x45, "printer-uri", uri)
    msg += _attr(0x42, "requesting-user-name", "radar")
    msg += extra
    if job:
        msg += b"\x02" + job
    return msg + b"\x03" + body


def ipp_parse(data):
    status = struct.unpack("!H", data[2:4])[0]
    attrs, off, last = {}, 8, None
    while off < len(data):
        tag = data[off]
        off += 1
        if tag == 0x03:
            break
        if tag < 0x10:
            continue
        nl = struct.unpack("!H", data[off:off + 2])[0]
        name = data[off + 2:off + 2 + nl].decode("utf-8", "replace")
        off += 2 + nl
        vl = struct.unpack("!H", data[off:off + 2])[0]
        raw = data[off + 2:off + 2 + vl]
        off += 2 + vl
        if tag in (0x21, 0x23) and vl == 4:
            val = struct.unpack("!i", raw)[0]
        elif tag == 0x22:
            val = bool(raw[0]) if raw else False
        elif tag in TEXT_TAGS or 0x30 <= tag <= 0x36:
            val = raw.decode("utf-8", "replace")
        else:
            val = None
        if nl:
            last = name
            attrs.setdefault(name, []).append(val)
        elif last:
            attrs[last].append(val)
    return status, attrs


def ipp_post(ip, path, payload, timeout=8):
    last_err = None
    for secure in (False, True):
        try:
            if secure:
                ctx = ssl.create_default_context()
                ctx.check_hostname = False
                ctx.verify_mode = ssl.CERT_NONE  # stampanti di casa = certificato autofirmato
                c = http.client.HTTPSConnection(ip, 631, timeout=timeout, context=ctx)
            else:
                c = http.client.HTTPConnection(ip, 631, timeout=timeout)
            c.request("POST", "/" + path.lstrip("/"), payload, {"Content-Type": "application/ipp"})
            r = c.getresponse()
            data = r.read()
            c.close()
            if r.status == 200 and len(data) >= 8:
                return ipp_parse(data)
            last_err = f"HTTP {r.status}"
        except Exception as e:  # noqa: BLE001
            last_err = str(e)
    raise RuntimeError(last_err or "nessuna risposta")


WANTED = ["printer-name", "printer-make-and-model", "printer-state", "printer-state-reasons",
          "printer-state-message", "printer-location", "printer-info", "marker-names",
          "marker-levels", "marker-colors", "marker-types", "document-format-supported",
          "color-supported", "printer-more-info", "queued-job-count", "printer-uuid"]


def get_attrs(ip, rp=None):
    paths = [rp] if rp else []
    paths += [p for p in ("ipp/print", "ipp", "", "ipp/printer", "printer") if p != rp]
    req_attrs = b"".join(_attr(0x44, "requested-attributes" if i == 0 else "", w)
                         for i, w in enumerate(WANTED))
    for path in paths:
        uri = f"ipp://{ip}:631/{path}"
        try:
            st, at = ipp_post(ip, path, ipp_request(0x000B, uri, req_attrs), timeout=4)
        except Exception:
            continue
        if st < 0x0100 and at.get("printer-state"):
            return path, at
    return None, None


STATES = {3: "pronta", 4: "in stampa", 5: "ferma"}


def describe(p):
    """Arricchisce un dispositivo con i dati IPP. Ritorna None se non è una stampante."""
    out = {"ip": p["ip"], "ports": sorted(p.get("ports", [])), "name": p.get("name"),
           "model": p.get("model"), "location": p.get("location"),
           "admin": p.get("admin") or f"http://{p['ip']}/", "ipp": False, "raw": 9100 in p.get("ports", [])}
    if 631 in p.get("ports", []) or "ipp" in p.get("services", set()) or p.get("rp"):
        path, at = get_attrs(p["ip"], p.get("rp"))
        if at:
            one = lambda k: (at.get(k) or [None])[0]  # noqa: E731
            out.update(ipp=True, path=path,
                       name=one("printer-info") or one("printer-name") or out["name"],
                       model=one("printer-make-and-model") or out["model"],
                       location=one("printer-location") or out["location"],
                       state=STATES.get(one("printer-state"), "sconosciuto"),
                       reasons=[r for r in at.get("printer-state-reasons", []) if r and r != "none"],
                       message=one("printer-state-message"),
                       color=bool(one("color-supported")),
                       formats=at.get("document-format-supported", []),
                       jobs=one("queued-job-count") or 0)
            if one("printer-more-info"):
                out["admin"] = one("printer-more-info")
            names, levels = at.get("marker-names", []), at.get("marker-levels", [])
            colors = at.get("marker-colors", [])
            out["inks"] = [{"name": n, "level": lv, "color": (colors[i] if i < len(colors) else "#888")}
                           for i, (n, lv) in enumerate(zip(names, levels))]
    if not out["ipp"] and not out["raw"] and not p.get("services"):
        return None
    out["name"] = out["name"] or out["model"] or f"Stampante {p['ip']}"
    return out


def scan():
    me = local_ip()
    found = port_scan(me)
    for ip, d in mdns_browse(me).items():
        cur = found.setdefault(ip, {"ip": ip, "ports": set(), "services": set()})
        cur["ports"] |= d.pop("ports")
        cur["services"] |= d.pop("services")
        cur.update({k: v for k, v in d.items() if v})
    with cf.ThreadPoolExecutor(max_workers=16) as ex:
        res = [r for r in ex.map(describe, found.values()) if r]
    return {"me": me, "subnet": str(ipaddress.ip_network(me + "/24", strict=False)),
            "printers": sorted(res, key=lambda r: r["ip"])}


# ─────────────────────────────── stampa ───────────────────────────────


def test_page_pdf():
    t = time.strftime("%d/%m/%Y %H:%M")
    lines = [("F1 28 Tf 60 760 Td", "Radar Stampanti"),
             ("F1 14 Tf 60 730 Td", "Pagina di prova - " + t),
             ("F1 12 Tf 60 700 Td", "Se leggi questo, la stampante funziona.")]
    stream = "".join(f"BT /{a.split()[0]} {' '.join(a.split()[1:])} ({s}) Tj ET\n" for a, s in lines)
    for i, (c, m, y, k) in enumerate([(1, 0, 0, 0), (0, 1, 0, 0), (0, 0, 1, 0), (0, 0, 0, 1)]):
        stream += f"{c} {m} {y} {k} k {60 + i * 125} 520 110 110 re f\n"
    stream += "0 0 0 1 K 2 w 40 40 515 762 re S\n"
    objs = ["<< /Type /Catalog /Pages 2 0 R >>",
            "<< /Type /Pages /Kids [3 0 R] /Count 1 >>",
            "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R "
            "/Resources << /Font << /F1 5 0 R >> >> >>",
            f"<< /Length {len(stream)} >>\nstream\n{stream}endstream",
            "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>"]
    pdf, offs = b"%PDF-1.4\n", []
    for i, o in enumerate(objs, 1):
        offs.append(len(pdf))
        pdf += f"{i} 0 obj\n{o}\nendobj\n".encode("latin-1")
    xref = len(pdf)
    pdf += f"xref\n0 {len(objs) + 1}\n0000000000 65535 f \n".encode()
    pdf += "".join(f"{o:010d} 00000 n \n" for o in offs).encode()
    pdf += f"trailer\n<< /Size {len(objs) + 1} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n".encode()
    return pdf


def print_doc(ip, path, data, mime, name, copies, use_raw=False):
    if not use_raw and path is not None:
        uri = f"ipp://{ip}:631/{path}"
        st, at = ipp_post(ip, path, ipp_request(0x000B, uri, _attr(0x44, "requested-attributes",
                                                                      "document-format-supported")))
        fmts = at.get("document-format-supported", [])
        fmt = mime if mime in fmts else "application/octet-stream"
        extra = _attr(0x42, "job-name", name[:120]) + _attr(0x49, "document-format", fmt)
        job = _attr(0x21, "copies", max(1, min(int(copies), 99))) if copies > 1 else b""
        st, at = ipp_post(ip, path, ipp_request(0x0002, uri, extra, job, data), timeout=60)
        if st >= 0x0400:
            raise RuntimeError(f"la stampante ha rifiutato il lavoro (IPP 0x{st:04x})")
        return {"ok": True, "via": "IPP", "job": (at.get("job-id") or [None])[0], "format": fmt}
    with socket.create_connection((ip, 9100), timeout=10) as s:
        for _ in range(max(1, int(copies))):
            s.sendall(data)
    return {"ok": True, "via": "RAW 9100"}


JOB_ATTRS = ["job-state", "job-state-reasons", "job-impressions-completed",
             "job-media-sheets-completed", "job-name", "job-state-message"]


def job_status(ip, path, job_id):
    uri = f"ipp://{ip}:631/{path}"
    extra = _attr(0x21, "job-id", int(job_id))
    extra += b"".join(_attr(0x44, "requested-attributes" if i == 0 else "", w) for i, w in enumerate(JOB_ATTRS))
    st, at = ipp_post(ip, path, ipp_request(0x0009, uri, extra), timeout=5)
    if st >= 0x0400:
        # lavoro non più presente in memoria: di solito vuol dire già stampato
        return {"state": 9, "gone": True}
    one = lambda k: (at.get(k) or [None])[0]  # noqa: E731
    return {"state": one("job-state") or 3, "pages": one("job-impressions-completed") or one("job-media-sheets-completed") or 0,
            "reasons": [r for r in at.get("job-state-reasons", []) if r and r != "none"],
            "message": one("job-state-message")}


def cancel_job(ip, path, job_id):
    uri = f"ipp://{ip}:631/{path}"
    st, _ = ipp_post(ip, path, ipp_request(0x0008, uri, _attr(0x21, "job-id", int(job_id))))
    if st >= 0x0400:
        raise RuntimeError(f"annullamento rifiutato (IPP 0x{st:04x})")
    return {"ok": True}


# ─────────────────────────────── server web ───────────────────────────────


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _json(self, obj, code=200):
        b = json.dumps(obj).encode()
        self.send_response(code)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(b)))
        self.end_headers()
        self.wfile.write(b)

    def _allowed(self):
        host = (self.headers.get("Host") or "").split(":")[0]
        return host in ("127.0.0.1", "localhost")  # blocca DNS-rebinding

    def do_GET(self):
        if not self._allowed():
            return self._json({"error": "host non permesso"}, 403)
        u = urllib.parse.urlparse(self.path)
        q = dict(urllib.parse.parse_qsl(u.query))
        if u.path in ("/", "/index.html"):
            with open(os.path.join(HERE, "index.html"), "rb") as f:
                b = f.read()
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(b)))
            self.end_headers()
            self.wfile.write(b)
        elif u.path == "/api/ping":
            self._json({"ok": True, "me": local_ip()})
        elif u.path == "/api/scan":
            self._json(scan())
        elif u.path == "/api/job":
            try:
                ipaddress.ip_address(q.get("ip", ""))
                self._json(job_status(q["ip"], q.get("path", ""), int(q.get("job", 0))))
            except Exception as e:  # noqa: BLE001
                self._json({"error": str(e)}, 502)
        elif u.path == "/api/printer":
            ip = q.get("ip", "")
            try:
                ipaddress.ip_address(ip)
            except ValueError:
                return self._json({"error": "IP non valido"}, 400)
            ports = {p for p in (631, 9100) if _open(ip, p, 1.5)}
            r = describe({"ip": ip, "ports": ports, "services": set(), "rp": q.get("path")})
            self._json(r or {"error": "Nessuna stampante risponde a " + ip}, 200 if r else 404)
        else:
            self._json({"error": "non trovato"}, 404)

    def do_POST(self):
        if not self._allowed():
            return self._json({"error": "host non permesso"}, 403)
        u = urllib.parse.urlparse(self.path)
        q = dict(urllib.parse.parse_qsl(u.query))
        ip = q.get("ip", "")
        try:
            ipaddress.ip_address(ip)
        except ValueError:
            return self._json({"error": "IP non valido"}, 400)
        path = q.get("path")
        path = None if path in (None, "null") else path
        try:
            if u.path == "/api/testpage":
                r = print_doc(ip, path, test_page_pdf(), "application/pdf", "Pagina di prova", 1,
                              use_raw=path is None)
            elif u.path == "/api/cancel":
                r = cancel_job(ip, path or "", int(q.get("job", 0)))
            elif u.path == "/api/print":
                n = int(self.headers.get("Content-Length", 0))
                if n <= 0 or n > 200 * 1024 * 1024:
                    return self._json({"error": "file vuoto o troppo grande"}, 400)
                data = self.rfile.read(n)
                r = print_doc(ip, path, data, self.headers.get("Content-Type", "application/octet-stream"),
                              q.get("name", "Documento"), int(q.get("copies", 1)), use_raw=path is None)
            else:
                return self._json({"error": "non trovato"}, 404)
            self._json(r)
        except Exception as e:  # noqa: BLE001
            self._json({"error": str(e)}, 502)


def main():
    srv = http.server.ThreadingHTTPServer(("127.0.0.1", PORT), Handler)
    url = f"http://127.0.0.1:{PORT}/"
    print(f"\n  Radar Stampanti attivo  →  {url}\n  Rete: {local_ip()}   (Ctrl+C per chiudere)\n")
    if "--no-browser" not in sys.argv:
        threading.Timer(0.6, lambda: webbrowser.open(url)).start()
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print("\n  Ciao!")


if __name__ == "__main__":
    main()
