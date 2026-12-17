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
import re
import secrets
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


def _route_ip(target):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect((target, 1))  # UDP: non parte nessun pacchetto, serve solo a sapere l'interfaccia
        return s.getsockname()[0]
    except OSError:
        return None
    finally:
        s.close()


def local_ips():
    """Indirizzi privati di questo dispositivo (Wi-Fi), il principale per primo."""
    cand = [_route_ip("10.255.255.255"), _route_ip("192.168.255.255"), _route_ip("8.8.8.8")]
    try:
        cand += socket.gethostbyname_ex(socket.gethostname())[2]
    except OSError:
        pass
    out = []
    for ip in cand:
        try:
            a = ipaddress.ip_address(ip or "")
        except ValueError:
            continue
        if a.is_private and not a.is_loopback and not a.is_link_local and ip not in out:
            out.append(ip)
    return out or ["127.0.0.1"]


def local_ip():
    return local_ips()[0]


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


SCAN_PORTS = (631, 9100, 80)
# Reti di casa più comuni + Wi-Fi Direct HP (192.168.223.x) ed Epson/Canon (192.168.223/192.168.49)
EXTRA_NETS = ["192.168.0.0/24", "192.168.1.0/24", "192.168.2.0/24", "192.168.10.0/24", "192.168.100.0/24",
              "192.168.178.0/24", "192.168.8.0/24", "192.168.223.0/24", "192.168.49.0/24", "10.0.0.0/24",
              "10.0.1.0/24", "172.16.0.0/24"]


def port_scan(nets, me):
    hosts = []
    for n in nets:
        hosts += [str(h) for h in ipaddress.ip_network(n).hosts() if str(h) not in me and str(h) not in hosts]
    jobs = [(h, p) for h in hosts for p in SCAN_PORTS]
    found = {}
    with cf.ThreadPoolExecutor(max_workers=256) as ex:
        for (h, p), ok in zip(jobs, ex.map(lambda j: _open(*j), jobs)):
            if ok:
                found.setdefault(h, {"ip": h, "ports": set(), "services": set()})["ports"].add(p)
    return found


# ─────────────────────────────── SSDP / UPnP e WS-Discovery (usati da HP, Epson, Canon…) ──────────────


def _udp_probe(my_ip, dest, payloads, timeout=2.5):
    replies = {}
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    try:
        sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_TTL, 4)
        try:
            sock.setsockopt(socket.IPPROTO_IP, socket.IP_MULTICAST_IF, socket.inet_aton(my_ip))
        except OSError:
            pass
        sock.bind(("", 0))
        for pl in payloads:
            sock.sendto(pl, dest)
        sock.settimeout(0.3)
        end = time.time() + timeout
        while time.time() < end:
            try:
                data, addr = sock.recvfrom(16000)
            except socket.timeout:
                continue
            replies[addr[0]] = replies.get(addr[0], "") + data.decode("utf-8", "replace")[:4000]
    except OSError:
        pass
    finally:
        sock.close()
    return replies


def ssdp_probe(my_ip):
    msg = lambda st: ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\n"  # noqa: E731
                      f"MX: 2\r\nST: {st}\r\n\r\n").encode()
    return _udp_probe(my_ip, ("239.255.255.250", 1900),
                      [msg("ssdp:all"), msg("urn:schemas-upnp-org:device:Printer:1"), msg("upnp:rootdevice")])


def wsd_probe(my_ip):
    mid = secrets.token_hex(16)
    mid = f"{mid[:8]}-{mid[8:12]}-{mid[12:16]}-{mid[16:20]}-{mid[20:]}"
    xml = ('<?xml version="1.0" encoding="utf-8"?><soap:Envelope xmlns:soap="http://www.w3.org/2003/05/soap-envelope" '
           'xmlns:wsa="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:wsd="http://schemas.xmlsoap.org/ws/2005/04/discovery" '
           'xmlns:wsdp="http://schemas.xmlsoap.org/ws/2006/02/devprof"><soap:Header>'
           '<wsa:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</wsa:To>'
           '<wsa:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</wsa:Action>'
           f'<wsa:MessageID>urn:uuid:{mid}</wsa:MessageID></soap:Header><soap:Body><wsd:Probe>'
           '<wsd:Types>wsdp:Device</wsd:Types></wsd:Probe></soap:Body></soap:Envelope>').encode()
    return _udp_probe(my_ip, ("239.255.255.250", 3702), [xml, xml])


PRINTER_WORDS = re.compile(r"print|stampant|imprim|drucker|laserjet|deskjet|officejet|envy|smart ?tank|photosmart|"
                           r"pixma|maxify|imageclass|ecotank|workforce|expression|brother|epson|canon|kyocera|"
                           r"lexmark|xerox|ricoh|pantum|\bhp\b|hewlett", re.I)


def http_title(ip):
    """Titolo della pagina web del dispositivo (le stampanti di solito si presentano col nome del modello)."""
    for scheme in ("http", "https"):
        try:
            if scheme == "https":
                ctx = ssl.create_default_context()
                ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE
                c = http.client.HTTPSConnection(ip, 443, timeout=2.5, context=ctx)
            else:
                c = http.client.HTTPConnection(ip, 80, timeout=2.5)
            c.request("GET", "/", headers={"User-Agent": "Mozilla/5.0"})
            r = c.getresponse()
            body = r.read(60000).decode("utf-8", "replace")
            server = r.getheader("Server", "") or ""
            c.close()
            if r.status in (301, 302, 303, 307, 308) and scheme == "http":
                continue
            m = re.search(r"<title[^>]*>(.*?)</title>", body, re.I | re.S)
            title = re.sub(r"\s+", " ", m.group(1)).strip() if m else ""
            return title[:80], server[:60], bool(PRINTER_WORDS.search(title + " " + server + " " + body[:3000]))
        except Exception:  # noqa: BLE001
            continue
    return "", "", False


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


def ipp_parse(data, groups=False):
    """Decodifica una risposta IPP. Con groups=True ritorna anche i singoli gruppi (es. un gruppo per lavoro)."""
    status = struct.unpack("!H", data[2:4])[0]
    attrs, grp, allg, off, last, depth = {}, None, [], 8, None, 0
    while off < len(data):
        tag = data[off]
        off += 1
        if tag == 0x03:
            break
        if tag < 0x10:
            grp = {}
            allg.append((tag, grp))
            continue
        nl = struct.unpack("!H", data[off:off + 2])[0]
        name = data[off + 2:off + 2 + nl].decode("utf-8", "replace")
        off += 2 + nl
        vl = struct.unpack("!H", data[off:off + 2])[0]
        raw = data[off + 2:off + 2 + vl]
        off += 2 + vl
        if tag == 0x34:  # inizio collezione: la saltiamo tutta
            if depth == 0 and nl:
                last = name
                attrs.setdefault(name, []).append("[collezione]")
            depth += 1
            continue
        if tag == 0x37:
            depth = max(0, depth - 1)
            continue
        if depth:
            continue
        if tag in (0x21, 0x23) and vl == 4:
            val = struct.unpack("!i", raw)[0]
        elif tag == 0x22:
            val = bool(raw[0]) if raw else False
        elif tag == 0x33 and vl == 8:
            val = "%d-%d" % struct.unpack("!ii", raw)
        elif tag == 0x32 and vl == 9:
            x, y, u = struct.unpack("!iiB", raw)
            val = f"{x}x{y}dpi" if u == 3 else f"{x}x{y}"
        elif tag in TEXT_TAGS or 0x30 <= tag <= 0x36:
            if tag in (0x35, 0x36) and vl >= 4:  # text/name con lingua
                ll = struct.unpack("!H", raw[:2])[0]
                raw = raw[4 + ll:]
            val = raw.decode("utf-8", "replace")
        else:
            val = None
        target = [attrs] + ([grp] if grp is not None else [])
        if nl:
            last = name
            for t in target:
                t.setdefault(name, []).append(val)
        elif last:
            for t in target:
                t.setdefault(last, []).append(val)
    if groups:
        return status, attrs, allg
    return status, attrs


def ipp_post(ip, path, payload, timeout=8, groups=False):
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
                return ipp_parse(data, groups)
            last_err = f"HTTP {r.status}"
        except Exception as e:  # noqa: BLE001
            last_err = str(e)
    raise RuntimeError(last_err or "nessuna risposta")


WANTED = ["printer-name", "printer-make-and-model", "printer-state", "printer-state-reasons",
          "printer-state-message", "printer-location", "printer-info", "marker-names",
          "marker-levels", "marker-colors", "marker-types", "document-format-supported",
          "color-supported", "printer-more-info", "queued-job-count", "printer-uuid", "printer-up-time"]


def _req_attrs(names):
    return b"".join(_attr(0x44, "requested-attributes" if i == 0 else "", w) for i, w in enumerate(names))


def get_attrs(ip, rp=None):
    paths = [rp] if rp else []
    paths += [p for p in ("ipp/print", "ipp", "", "ipp/printer", "printer") if p != rp]
    req_attrs = _req_attrs(WANTED)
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


def inks_from(at):
    names, levels = at.get("marker-names", []), at.get("marker-levels", [])
    colors, types = at.get("marker-colors", []), at.get("marker-types", [])
    return [{"name": n, "level": lv, "color": colors[i] if i < len(colors) else "",
             "type": types[i] if i < len(types) else ""} for i, (n, lv) in enumerate(zip(names, levels))]


JOB_LIST_ATTRS = ["job-id", "job-name", "job-state", "job-state-reasons", "job-originating-user-name",
                  "job-impressions", "job-impressions-completed", "job-media-sheets-completed",
                  "time-at-creation", "time-at-completed"]


def get_jobs(ip, path, which, limit):
    uri = f"ipp://{ip}:631/{path}"
    extra = _attr(0x44, "which-jobs", which) + _attr(0x21, "limit", limit) + _req_attrs(JOB_LIST_ATTRS)
    st, _, groups = ipp_post(ip, path, ipp_request(0x000A, uri, extra), timeout=5, groups=True)
    if st >= 0x0400:
        return []
    jobs = []
    for tag, g in groups:
        if tag != 0x02 or "job-id" not in g:
            continue
        one = lambda k: (g.get(k) or [None])[0]  # noqa: E731
        jobs.append({"id": one("job-id"), "name": one("job-name") or "", "state": one("job-state") or 3,
                     "reasons": [r for r in g.get("job-state-reasons", []) if r and r != "none"],
                     "user": one("job-originating-user-name") or "",
                     "pages": one("job-impressions-completed") or one("job-media-sheets-completed") or 0,
                     "total": one("job-impressions") or 0,
                     "created": one("time-at-creation"), "completed": one("time-at-completed")})
    return jobs


def printer_status(ip, path):
    """Stato reale letto dalla stampante: stato, avvisi, inchiostri e coda di stampa."""
    uri = f"ipp://{ip}:631/{path}"
    st, at = ipp_post(ip, path, ipp_request(0x000B, uri, _req_attrs(
        ["printer-state", "printer-state-reasons", "printer-state-message", "queued-job-count",
         "marker-names", "marker-levels", "marker-colors", "marker-types", "printer-up-time"])), timeout=5)
    one = lambda k: (at.get(k) or [None])[0]  # noqa: E731
    up = one("printer-up-time")
    out = {"state": STATES.get(one("printer-state"), "sconosciuto"), "message": one("printer-state-message"),
           "reasons": [r for r in at.get("printer-state-reasons", []) if r and r != "none"],
           "inks": inks_from(at), "queued": one("queued-job-count") or 0, "jobs": [], "done": []}
    try:
        out["jobs"] = get_jobs(ip, path, "not-completed", 20)
        out["done"] = get_jobs(ip, path, "completed", 6)
    except Exception:  # noqa: BLE001
        out["jobs_error"] = True
    for j in out["jobs"] + out["done"]:  # "quanti secondi fa", calcolato sull'orologio della stampante
        for k in ("created", "completed"):
            j[k + "_ago"] = (up - j[k]) if (up and j.get(k) and j[k] > 0) else None
    return out


PANEL_KEYS = ["printer-make-and-model", "printer-name", "printer-dns-sd-name", "printer-info", "printer-location",
              "printer-firmware-string-version", "printer-device-id", "printer-uuid", "printer-up-time",
              "pages-per-minute", "pages-per-minute-color", "media-ready", "media-supported", "media-default",
              "sides-supported", "print-quality-supported", "printer-resolution-supported", "color-supported",
              "document-format-supported", "printer-more-info", "printer-supply-info-uri", "printer-icons",
              "printer-impressions-completed", "printer-media-sheets-completed", "printer-geo-location",
              "copies-supported", "printer-kind", "printer-organization", "ipp-versions-supported"]


def printer_panel(ip, path):
    """Tutto quello che la stampante dice di sé (Get-Printer-Attributes "all")."""
    uri = f"ipp://{ip}:631/{path}"
    st, at = ipp_post(ip, path, ipp_request(0x000B, uri, _req_attrs(["all", "media-col-database"])), timeout=8)
    if st >= 0x0400:
        raise RuntimeError(f"la stampante non ha risposto (IPP 0x{st:04x})")
    clean = {k: [v for v in vals if v is not None] for k, vals in at.items()
             if k not in ("attributes-charset", "attributes-natural-language")}
    return {"key": {k: clean[k] for k in PANEL_KEYS if k in clean},
            "all": {k: v for k, v in sorted(clean.items()) if v and v != ["[collezione]"]}}


def describe(p):
    """Arricchisce un dispositivo con i dati IPP. Ritorna None se non è una stampante."""
    out = {"ip": p["ip"], "ports": sorted(p.get("ports", [])), "name": p.get("name"),
           "model": p.get("model"), "location": p.get("location"),
           "admin": p.get("admin") or f"http://{p['ip']}/", "ipp": False, "raw": 9100 in p.get("ports", [])}
    if 631 in p.get("ports", []) or "ipp" in p.get("services", set()) or "ipps" in p.get("services", set()) or p.get("rp"):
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
            out["inks"] = inks_from(at)
    if not out["ipp"] and p.get("hint") and 631 not in p.get("ports", []):
        # trovata da SSDP/WSD/pagina web ma la porta IPP non aveva risposto alla scansione: riprovo con calma
        path, at = get_attrs(p["ip"], p.get("rp"))
        if at:
            p["ports"].add(631)
            return describe(p)
    if not out["ipp"] and not out["raw"] and not p.get("services") and not p.get("hint"):
        return None
    out["name"] = out["name"] or p.get("hint_name") or out["model"] or f"Stampante {p['ip']}"
    if not out["ipp"] and not out["raw"]:
        out["noprint"] = True  # vista in rete ma non accetta stampe da qui
    out["via"] = sorted(p.get("seen", []))
    return out


def _hint_from(text):
    t = re.sub(r"<[^>]+>", " ", text)
    for pat in (r"(?im)^SERVER:\s*(.+)$", r"(?i)<(?:\w+:)?ModelName[^>]*>([^<]+)<", r"(?i)<(?:\w+:)?FriendlyName[^>]*>([^<]+)<"):
        m = re.search(pat, text)
        if m and PRINTER_WORDS.search(m.group(1)):
            parts = [x.strip() for x in m.group(1).split(";") if PRINTER_WORDS.search(x) and "server" not in x.lower()]
            return (parts[0] if parts else m.group(1).strip())[:60]
    return None


def scan(deep=False):
    t0 = time.time()
    mes = local_ips()
    me = mes[0]
    nets = [str(ipaddress.ip_network(ip + "/24", strict=False)) for ip in mes if not ip.startswith("127.")]
    if deep:
        nets += [n for n in EXTRA_NETS if n not in nets]
    with cf.ThreadPoolExecutor(max_workers=4) as ex:
        f_ports = ex.submit(port_scan, nets, mes)
        f_mdns = ex.submit(mdns_browse, me)
        f_ssdp = ex.submit(ssdp_probe, me)
        f_wsd = ex.submit(wsd_probe, me)
        found, md, ss, ws = f_ports.result(), f_mdns.result(), f_ssdp.result(), f_wsd.result()
    new = lambda ip: found.setdefault(ip, {"ip": ip, "ports": set(), "services": set()})  # noqa: E731
    for ip, d in md.items():
        cur = new(ip)
        cur["ports"] |= d.pop("ports")
        cur["services"] |= d.pop("services")
        cur.update({k: v for k, v in d.items() if v})
        cur.setdefault("seen", set()).add("Bonjour")
    for ip, txt in ss.items():
        cur = new(ip)
        cur.setdefault("seen", set()).add("UPnP")
        if re.search(r"printer", txt, re.I) or _hint_from(txt):
            cur["hint"] = True
            cur["hint_name"] = cur.get("hint_name") or _hint_from(txt)
    for ip, txt in ws.items():
        cur = new(ip)
        cur.setdefault("seen", set()).add("WSD")
        if re.search(r"print", txt, re.I):
            cur["hint"] = True
    # pagina web: per tutto ciò che ha la porta 80 aperta ma non è già una stampante sicura
    web = [d for d in found.values() if 80 in d["ports"] and not ({631, 9100} & d["ports"]) and not d.get("services")]
    with cf.ThreadPoolExecutor(max_workers=24) as ex:
        for d, (title, server, isp) in zip(web, ex.map(lambda d: http_title(d["ip"]), web)):
            d["title"], d["server"] = title, server
            if isp:
                d["hint"] = True
                d["hint_name"] = d.get("hint_name") or title or None
    with cf.ThreadPoolExecutor(max_workers=16) as ex:
        res = [r for r in ex.map(describe, found.values()) if r]
    pips = {r["ip"] for r in res}
    others = [{"ip": d["ip"], "ports": sorted(d["ports"]), "title": d.get("title") or d.get("server") or "",
               "via": sorted(d.get("seen", []))} for d in found.values() if d["ip"] not in pips]
    return {"me": me, "mes": mes, "subnet": ", ".join(nets[:3]) + (f" (+{len(nets) - 3})" if len(nets) > 3 else ""),
            "deep": deep, "seconds": round(time.time() - t0, 1), "devices": len(found),
            "printers": sorted(res, key=lambda r: r["ip"]),
            "others": sorted(others, key=lambda o: tuple(int(x) for x in o["ip"].split(".")))[:60]}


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


JOB_ATTRS = ["job-state", "job-state-reasons", "job-impressions-completed", "job-impressions",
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
    return {"state": one("job-state") or 3, "total": one("job-impressions") or 0, "pages": one("job-impressions-completed") or one("job-media-sheets-completed") or 0,
            "reasons": [r for r in at.get("job-state-reasons", []) if r and r != "none"],
            "message": one("job-state-message")}


def cancel_job(ip, path, job_id):
    uri = f"ipp://{ip}:631/{path}"
    st, _ = ipp_post(ip, path, ipp_request(0x0008, uri, _attr(0x21, "job-id", int(job_id))))
    if st >= 0x0400:
        raise RuntimeError(f"annullamento rifiutato (IPP 0x{st:04x})")
    return {"ok": True}


# ─────────────────────────────── server web ───────────────────────────────

# Dal telefono (stesso Wi-Fi) si entra solo con la chiave segreta stampata all'avvio.
KEY_FILE = os.path.join(os.path.expanduser("~"), ".radar_stampanti_chiave")
LAN = "--solo-pc" not in sys.argv


def load_key():
    try:
        with open(KEY_FILE) as f:
            k = f.read().strip()
            if len(k) >= 8:
                return k
    except OSError:
        pass
    k = secrets.token_urlsafe(8)
    try:
        with open(KEY_FILE, "w") as f:
            f.write(k)
    except OSError:
        pass
    return k


KEY = load_key()


def _ip_arg(q):
    ip = q.get("ip", "")
    ipaddress.ip_address(ip)  # ValueError se non valido
    return ip


def _path_arg(q):
    p = q.get("path")
    return None if p in (None, "null") else p


PING_PNG = bytes.fromhex("89504e470d0a1a0a0000000d4948445200000001000000010806000000"
                         "1f15c4890000000d49444154789c6360000002000154a24f5d0000000049454e44ae426082")


class Handler(http.server.BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def _send(self, code, body, ctype, extra=None):
        self.send_response(code)
        self.send_header("Content-Type", ctype)
        self.send_header("Content-Length", str(len(body)))
        self.send_header("Cache-Control", "no-store")
        for k, v in (extra or {}).items():
            self.send_header(k, v)
        self.end_headers()
        self.wfile.write(body)

    def _json(self, obj, code=200):
        self._send(code, json.dumps(obj).encode(), "application/json")

    def _local_client(self):
        return self.client_address[0] in ("127.0.0.1", "::1")

    def _allowed(self, q):
        host = (self.headers.get("Host") or "").rsplit(":", 1)[0].strip("[]")
        if self._local_client() and host in ("127.0.0.1", "localhost"):
            return True
        if not LAN or host != local_ip():  # blocca DNS-rebinding
            return False
        cookie = self.headers.get("Cookie") or ""
        given = q.get("k") or next((c.split("=", 1)[1] for c in cookie.split("; ") if c.startswith("rk=")), "")
        return secrets.compare_digest(given, KEY)

    def do_GET(self):
        u = urllib.parse.urlparse(self.path)
        q = dict(urllib.parse.parse_qsl(u.query))
        if not self._allowed(q):
            return self._send(403, "Serve il link con la chiave: lo trovi nella finestra di radar.py".encode(),
                              "text/plain; charset=utf-8")
        try:
            if u.path in ("/", "/index.html"):
                with open(os.path.join(HERE, "index.html"), "rb") as f:
                    b = f.read()
                extra = {"Set-Cookie": f"rk={KEY}; Path=/; HttpOnly; SameSite=Strict; Max-Age=31536000"} if q.get("k") else {}
                return self._send(200, b, "text/html; charset=utf-8", extra)
            if u.path == "/ping.png":  # serve all'index.html aperto come file per capire che radar.py è acceso
                return self._send(200, PING_PNG, "image/png")
            if u.path == "/api/ping":
                return self._json({"ok": True, "me": local_ip(),
                                   "phone": f"http://{local_ip()}:{PORT}/?k={KEY}" if LAN and self._local_client() else None})
            if u.path == "/api/scan":
                return self._json(scan(deep=q.get("deep") == "1"))
            if u.path == "/api/printer":
                ip = _ip_arg(q)
                ports = {p for p in (631, 9100) if _open(ip, p, 2)}
                title = "" if ports else http_title(ip)[0]
                r = describe({"ip": ip, "ports": ports, "services": set(), "rp": _path_arg(q),
                              "hint": bool(ports or title), "hint_name": title or None}) if (ports or title) else None
                return self._json(r or {"error": "Nessuna stampante risponde a " + ip}, 200 if r else 404)
            if u.path == "/api/status":
                return self._json(printer_status(_ip_arg(q), _path_arg(q) or ""))
            if u.path == "/api/panel":
                return self._json(printer_panel(_ip_arg(q), _path_arg(q) or ""))
            if u.path == "/api/job":
                return self._json(job_status(_ip_arg(q), _path_arg(q) or "", int(q.get("job", 0))))
            if u.path == "/api/icon":  # foto della stampante presa dalla stampante stessa
                ip, url = _ip_arg(q), urllib.parse.urlparse(q.get("url", ""))
                if url.hostname != ip or url.scheme not in ("http", "https"):
                    return self._json({"error": "url non permesso"}, 400)
                ctx = ssl.create_default_context()
                ctx.check_hostname, ctx.verify_mode = False, ssl.CERT_NONE
                cls = http.client.HTTPSConnection if url.scheme == "https" else http.client.HTTPConnection
                kw = {"context": ctx} if url.scheme == "https" else {}
                c = cls(ip, url.port or (443 if url.scheme == "https" else 80), timeout=5, **kw)
                c.request("GET", url.path + (("?" + url.query) if url.query else ""))
                r = c.getresponse()
                data = r.read(2_000_000)
                ct = r.getheader("Content-Type", "image/png")
                if r.status != 200 or not ct.startswith("image/"):
                    return self._json({"error": "icona non disponibile"}, 404)
                return self._send(200, data, ct)
            return self._json({"error": "non trovato"}, 404)
        except ValueError:
            return self._json({"error": "IP non valido"}, 400)
        except Exception as e:  # noqa: BLE001
            return self._json({"error": str(e)}, 502)

    def do_POST(self):
        u = urllib.parse.urlparse(self.path)
        q = dict(urllib.parse.parse_qsl(u.query))
        if not self._allowed(q):
            return self._json({"error": "non autorizzato"}, 403)
        try:
            ip, path = _ip_arg(q), _path_arg(q)
            if u.path == "/api/testpage":
                r = print_doc(ip, path, test_page_pdf(), "application/pdf", "Pagina di prova", 1,
                              use_raw=path is None)
            elif u.path == "/api/print":
                n = int(self.headers.get("Content-Length", 0))
                if n <= 0 or n > 200 * 1024 * 1024:
                    return self._json({"error": "file vuoto o troppo grande"}, 400)
                data = self.rfile.read(n)
                r = print_doc(ip, path, data, self.headers.get("Content-Type", "application/octet-stream"),
                              q.get("name", "Documento"), int(q.get("copies", 1)), use_raw=path is None)
            elif u.path == "/api/cancel":
                r = cancel_job(ip, path or "", int(q.get("job", 0)))
            else:
                return self._json({"error": "non trovato"}, 404)
            self._json(r)
        except ValueError:
            self._json({"error": "IP non valido"}, 400)
        except Exception as e:  # noqa: BLE001
            self._json({"error": str(e)}, 502)


def main():
    host = "0.0.0.0" if LAN else "127.0.0.1"
    srv = http.server.ThreadingHTTPServer((host, PORT), Handler)
    url = f"http://127.0.0.1:{PORT}/"
    print(f"\n  Radar Stampanti attivo  →  {url}")
    if LAN:
        print(f"  Dal telefono (stesso Wi-Fi) →  http://{local_ip()}:{PORT}/?k={KEY}")
    print("  (Ctrl+C per chiudere)\n")
    if "--no-browser" not in sys.argv:
        threading.Timer(0.6, lambda: webbrowser.open(url)).start()
    try:
        srv.serve_forever()
    except KeyboardInterrupt:
        print("\n  Ciao!")


if __name__ == "__main__":
    main()
