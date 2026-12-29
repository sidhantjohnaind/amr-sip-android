#!/usr/bin/env python3
"""
Standalone SIP + AMR-NB / PCMA / PCMU RTP test server for AMR SIP Android.

Features:
  - Outgoing tests (dial from phone):
      1000 -> Welcome beep + live RTP Echo (measures phone mic RMS & speech/silence)
      2000 -> Continuous 440/554/659 Hz chime (test phone speaker/RX)
      3000 -> Beep, record 3s of phone audio, double beep, replay loop
      4000 -> Force PCMA/8000 (isolates AMR-NB codec vs Android audio device)
  - Incoming tests (server calls registered phone):
      Web UI at http://<host>:5071  OR  HTTP GET/POST /api/call?mode=echo|tone|record
  - Zero external Python deps; uses system libopencore-amrnb.so via ctypes when present
    to generate real AMR-NB Mode 7 (12.2 kbps) tones and decode incoming audio RMS.
"""

from __future__ import annotations

import argparse
import ctypes
import html
import http.server
import json
import math
import random
import re
import socket
import struct
import threading
import time
import urllib.parse
from collections import deque
from dataclasses import dataclass, field
from typing import Dict, List, Optional, Tuple


# ---------------------------------------------------------------------------
# Audio helpers: linear16 <-> G.711 A-law / u-law + optional libopencore-amrnb
# ---------------------------------------------------------------------------

def linear_to_alaw(sample: int) -> int:
    sample = max(-32768, min(32767, sample))
    sign = 0x00 if sample >= 0 else 0x80
    if sample < 0:
        sample = -sample - 1
    if sample > 32767:
        sample = 32767
    if sample >= 256:
        exp = 7
        mask = 0x4000
        while exp > 1 and not (sample & mask):
            exp -= 1
            mask >>= 1
        mant = (sample >> (exp + 3)) & 0x0F
        aval = (exp << 4) | mant
    else:
        aval = sample >> 4
    return (aval | sign) ^ 0x55


def linear_to_ulaw(sample: int) -> int:
    sample = max(-32768, min(32767, sample))
    sign = 0x80 if sample < 0 else 0x00
    if sample < 0:
        sample = -sample
    sample = min(sample, 32635) + 0x84
    exp = 7
    mask = 0x4000
    while exp > 0 and not (sample & mask):
        exp -= 1
        mask >>= 1
    mant = (sample >> (exp + 3)) & 0x0F
    return (~(sign | (exp << 4) | mant)) & 0xFF


def alaw_to_linear(a: int) -> int:
    a ^= 0x55
    sign = a & 0x80
    exp = (a & 0x70) >> 4
    mant = a & 0x0F
    val = (mant << 4) + 8
    if exp != 0:
        val += 0x100
        if exp > 1:
            val <<= (exp - 1)
    return -val if sign else val


def ulaw_to_linear(u: int) -> int:
    u = (~u) & 0xFF
    sign = u & 0x80
    exp = (u & 0x70) >> 4
    mant = u & 0x0F
    val = ((mant << 3) + 0x84) << exp
    val -= 0x84
    return -val if sign else val


def calc_rms_db(samples: List[int]) -> Tuple[float, float]:
    if not samples:
        return 0.0, -96.0
    sq = sum(s * s for s in samples) / len(samples)
    rms = math.sqrt(sq)
    db = 20.0 * math.log10(max(rms, 1e-6) / 32768.0)
    return rms, db


class AmrNbCodec:
    """Optional ctypes wrapper around libopencore-amrnb.so."""

    MODE_MR122 = 7  # 12.2 kbps (32 bytes incl. ToC byte)

    def __init__(self) -> None:
        self.lib = None
        self.enc = None
        self.dec = None
        self._lock = threading.Lock()
        for name in (
            "libopencore-amrnb.so.0",
            "libopencore-amrnb.so",
            "/usr/lib/x86_64-linux-gnu/libopencore-amrnb.so.0",
            "/usr/lib/aarch64-linux-gnu/libopencore-amrnb.so.0",
        ):
            try:
                lib = ctypes.CDLL(name)
                lib.Encoder_Interface_init.argtypes = [ctypes.c_int]
                lib.Encoder_Interface_init.restype = ctypes.c_void_p
                lib.Encoder_Interface_Encode.argtypes = [
                    ctypes.c_void_p,
                    ctypes.c_int,
                    ctypes.POINTER(ctypes.c_short),
                    ctypes.POINTER(ctypes.c_ubyte),
                    ctypes.c_int,
                ]
                lib.Encoder_Interface_Encode.restype = ctypes.c_int
                lib.Decoder_Interface_init.argtypes = []
                lib.Decoder_Interface_init.restype = ctypes.c_void_p
                lib.Decoder_Interface_Decode.argtypes = [
                    ctypes.c_void_p,
                    ctypes.POINTER(ctypes.c_ubyte),
                    ctypes.POINTER(ctypes.c_short),
                    ctypes.c_int,
                ]
                lib.Decoder_Interface_Decode.restype = None
                self.lib = lib
                self.enc = lib.Encoder_Interface_init(0)
                self.dec = lib.Decoder_Interface_init()
                break
            except Exception:
                continue

    @property
    def available(self) -> bool:
        return self.lib is not None and bool(self.enc) and bool(self.dec)

    def encode_frame_octet_aligned(self, pcm160: List[int]) -> bytes:
        """Encodes 160 samples (20 ms @ 8 kHz) -> RFC 4867 octet-aligned RTP payload."""
        if not self.available:
            return b"\xF0\x7C"  # CMR=15, NO_DATA
        with self._lock:
            in_buf = (ctypes.c_short * 160)(*pcm160)
            out_buf = (ctypes.c_ubyte * 64)()
            n = self.lib.Encoder_Interface_Encode(
                self.enc, self.MODE_MR122, in_buf, out_buf, 1
            )
            toc_and_speech = bytes(out_buf[:n])
            return b"\xF0" + toc_and_speech  # CMR=15 (no mode request)

    def decode_rtp_payload(self, payload: bytes) -> Tuple[int, List[int]]:
        """Returns (frame_type, 160 pcm samples) from RFC 4867 octet-aligned payload."""
        if len(payload) < 2:
            return 15, []
        toc = payload[1]
        ft = (toc >> 3) & 0x0F
        if not self.available or ft == 15:
            return ft, []
        frame = payload[1:]
        with self._lock:
            in_buf = (ctypes.c_ubyte * len(frame))(*frame)
            out_buf = (ctypes.c_short * 160)()
            self.lib.Decoder_Interface_Decode(self.dec, in_buf, out_buf, 0)
            return ft, list(out_buf)


def synth_pcm_frames(pattern: List[Tuple[float, float, int]]) -> List[List[int]]:
    """
    pattern: list of (freq_hz, amplitude_0_to_1, duration_ms).
    Returns list of 160-sample (20 ms @ 8 kHz) PCM frames.
    """
    frames: List[List[int]] = []
    phase = 0.0
    sr = 8000
    for freq, amp, dur_ms in pattern:
        total = max(160, (sr * dur_ms // 1000 // 160) * 160)
        buf: List[int] = []
        for i in range(total):
            # Short 8 ms fade in/out to avoid clicks
            env = 1.0
            fade = 64
            if i < fade:
                env = i / fade
            elif i > total - fade:
                env = (total - i) / fade
            if freq <= 0:
                val = 0
            else:
                val = int(math.sin(phase) * 32767 * amp * env)
                phase += 2.0 * math.pi * freq / sr
            buf.append(val)
            if len(buf) == 160:
                frames.append(buf)
                buf = []
    return frames


def encode_frames(frames: List[List[int]], codec_name: str, amr: AmrNbCodec) -> List[bytes]:
    out: List[bytes] = []
    cname = codec_name.upper()
    for pcm in frames:
        if cname == "AMR":
            out.append(amr.encode_frame_octet_aligned(pcm))
        elif cname == "PCMA":
            out.append(bytes(linear_to_alaw(s) for s in pcm))
        else:
            out.append(bytes(linear_to_ulaw(s) for s in pcm))
    return out


# ---------------------------------------------------------------------------
# SIP parsing & building helpers
# ---------------------------------------------------------------------------

def detect_lan_ip() -> str:
    try:
        s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        s.connect(("8.8.8.8", 80))
        ip = s.getsockname()[0]
        s.close()
        return ip
    except Exception:
        return "127.0.0.1"


def parse_sip_message(raw: bytes) -> Tuple[str, Dict[str, str], List[str], str]:
    text = raw.decode("utf-8", errors="replace")
    if "\r\n\r\n" in text:
        hdr_part, body = text.split("\r\n\r\n", 1)
        lines = hdr_part.split("\r\n")
    elif "\n\n" in text:
        hdr_part, body = text.split("\n\n", 1)
        lines = hdr_part.split("\n")
    else:
        lines = text.splitlines()
        body = ""
    start_line = lines[0].strip() if lines else ""
    headers: Dict[str, str] = {}
    vias: List[str] = []
    short_map = {
        "v": "via",
        "f": "from",
        "t": "to",
        "i": "call-id",
        "m": "contact",
        "c": "content-type",
        "l": "content-length",
    }
    for ln in lines[1:]:
        if ":" not in ln:
            continue
        k, v = ln.split(":", 1)
        key = k.strip().lower()
        key = short_map.get(key, key)
        val = v.strip()
        if key == "via":
            vias.append(val)
        if key not in headers:
            headers[key] = val
    return start_line, headers, vias, body


def extract_user(uri: str) -> str:
    m = re.search(r"sips?:([^@>;\s]+)", uri, re.I)
    return m.group(1) if m else ""


def extract_contact_addr(contact: str, fallback: Tuple[str, int]) -> Tuple[str, int]:
    m = re.search(r"sips?:(?:[^@>]+@)?\[?([^\]:;>\s]+)\]?(?::(\d+))?", contact, re.I)
    if not m:
        return fallback
    ip = m.group(1)
    port = int(m.group(2)) if m.group(2) else 5060
    return ip, port


def add_to_tag(to_hdr: str, tag: str) -> str:
    if ";tag=" in to_hdr.lower():
        return to_hdr
    return f"{to_hdr};tag={tag}"


def build_response(
    code: int,
    reason: str,
    headers: Dict[str, str],
    vias: List[str],
    to_tag: str,
    contact: Optional[str] = None,
    body: str = "",
    content_type: str = "application/sdp",
    extra_headers: Optional[List[str]] = None,
) -> bytes:
    lines = [f"SIP/2.0 {code} {reason}"]
    for v in vias:
        lines.append(f"Via: {v}")
    lines.append(f"From: {headers.get('from', '')}")
    lines.append(f"To: {add_to_tag(headers.get('to', ''), to_tag)}")
    lines.append(f"Call-ID: {headers.get('call-id', '')}")
    lines.append(f"CSeq: {headers.get('cseq', '')}")
    if contact:
        lines.append(f"Contact: {contact}")
    if extra_headers:
        lines.extend(extra_headers)
    if body:
        lines.append(f"Content-Type: {content_type}")
    lines.append(f"Content-Length: {len(body.encode('utf-8'))}")
    return ("\r\n".join(lines) + "\r\n\r\n" + body).encode("utf-8")


def parse_sdp(sdp: str) -> Dict:
    res = {"ip": "", "port": 0, "codecs": []}  # codecs: list of (pt, name, rate, fmtp)
    fmtps: Dict[int, str] = {}
    rtpmaps: Dict[int, Tuple[str, int]] = {}
    m_pts: List[int] = []
    for raw in sdp.splitlines():
        ln = raw.strip()
        if ln.startswith("c=IN IP4 "):
            ip = ln.split()[-1]
            if ip and ip != "0.0.0.0":
                res["ip"] = ip
        elif ln.startswith("m=audio "):
            parts = ln.split()
            if len(parts) >= 4:
                try:
                    res["port"] = int(parts[1])
                except ValueError:
                    pass
                for p in parts[3:]:
                    try:
                        m_pts.append(int(p))
                    except ValueError:
                        pass
        elif ln.startswith("a=rtpmap:"):
            m = re.match(r"a=rtpmap:(\d+)\s+([^/\s]+)/(\d+)", ln, re.I)
            if m:
                rtpmaps[int(m.group(1))] = (m.group(2).upper(), int(m.group(3)))
        elif ln.startswith("a=fmtp:"):
            m = re.match(r"a=fmtp:(\d+)\s+(.*)", ln, re.I)
            if m:
                fmtps[int(m.group(1))] = m.group(2).strip()
    for pt in m_pts:
        if pt in rtpmaps:
            name, rate = rtpmaps[pt]
        elif pt == 8:
            name, rate = "PCMA", 8000
        elif pt == 0:
            name, rate = "PCMU", 8000
        else:
            continue
        res["codecs"].append((pt, name, rate, fmtps.get(pt, "")))
    return res


def build_sdp(ip: str, rtp_port: int, offered: List[Tuple[int, str, int, str]], amr_ok: bool, force_pcma: bool = False) -> Tuple[str, Optional[Tuple[int, str, str]]]:
    chosen: Optional[Tuple[int, str, str]] = None
    if force_pcma:
        for pt, name, rate, fmtp in offered:
            if name == "PCMA" and rate == 8000:
                chosen = (pt, "PCMA", "")
                break
    if chosen is None and amr_ok:
        for pt, name, rate, fmtp in offered:
            if name == "AMR" and rate == 8000:
                # Match peer's octet-align setting cleanly
                out_fmtp = "octet-align=1;mode-set=7" if "octet-align=1" in fmtp.lower() else "octet-align=1"
                if "octet-align=1" not in fmtp.lower() and fmtp:
                    out_fmtp = "octet-align=1"
                chosen = (pt, "AMR", out_fmtp)
                break
    if chosen is None:
        for want in ("PCMA", "PCMU"):
            for pt, name, rate, fmtp in offered:
                if name == want and rate == 8000:
                    chosen = (pt, want, "")
                    break
            if chosen:
                break
    if chosen is None:
        return "", None
    pt, name, fmtp = chosen
    lines = [
        "v=0",
        f"o=amrsiptest 1 1 IN IP4 {ip}",
        "s=AMR SIP Test Server",
        f"c=IN IP4 {ip}",
        "t=0 0",
        f"m=audio {rtp_port} RTP/AVP {pt}",
        f"a=rtpmap:{pt} {name}/8000",
    ]
    if fmtp:
        lines.append(f"a=fmtp:{pt} {fmtp}")
    lines += ["a=ptime:20", "a=sendrecv"]
    return ("\r\n".join(lines) + "\r\n"), chosen


def build_offer_sdp(ip: str, rtp_port: int, amr_ok: bool) -> str:
    pts = ["96", "8", "0"] if amr_ok else ["8", "0"]
    lines = [
        "v=0",
        f"o=amrsiptest 2 2 IN IP4 {ip}",
        "s=AMR SIP Incoming Test",
        f"c=IN IP4 {ip}",
        "t=0 0",
        f"m=audio {rtp_port} RTP/AVP {' '.join(pts)}",
    ]
    if amr_ok:
        lines += [
            "a=rtpmap:96 AMR/8000",
            "a=fmtp:96 octet-align=1",
        ]
    lines += [
        "a=rtpmap:8 PCMA/8000",
        "a=rtpmap:0 PCMU/8000",
        "a=ptime:20",
        "a=sendrecv",
    ]
    return "\r\n".join(lines) + "\r\n"


# ---------------------------------------------------------------------------
# Registration & Call Session State
# ---------------------------------------------------------------------------

@dataclass
class Registration:
    user: str
    contact_uri: str
    target_addr: Tuple[str, int]
    expires_at: float
    last_seen: float = field(default_factory=time.time)


class CallSession:
    def __init__(
        self,
        server: "SipTestServer",
        call_id: str,
        direction: str,  # "INBOUND_TO_SERVER" (phone dialed us) or "OUTBOUND_TO_PHONE" (we dialed phone)
        mode: str,       # "echo" | "tone" | "record" | "pcma"
        peer_sip_addr: Tuple[str, int],
        remote_rtp: Tuple[str, int],
        local_rtp_port: int,
        codec_pt: int,
        codec_name: str,
        from_hdr: str,
        to_hdr: str,
        cseq_num: int,
    ) -> None:
        self.server = server
        self.call_id = call_id
        self.direction = direction
        self.mode = mode
        self.peer_sip_addr = peer_sip_addr
        self.remote_rtp = remote_rtp
        self.actual_rx_addr: Optional[Tuple[str, int]] = None
        self.local_rtp_port = local_rtp_port
        self.codec_pt = codec_pt
        self.codec_name = codec_name
        self.from_hdr = from_hdr
        self.to_hdr = to_hdr
        self.cseq_num = cseq_num

        self.active = False
        self.answered = False
        self.stopped = threading.Event()
        self.sock: Optional[socket.socket] = None
        self.ssrc = random.randint(1, 0xFFFFFFFF)
        self.seq = random.randint(1, 20000)
        self.ts = random.randint(1, 100000)

        self.tx_pkts = 0
        self.tx_bytes = 0
        self.rx_pkts = 0
        self.rx_bytes = 0
        self.rx_speech_pkts = 0
        self.rx_silence_pkts = 0
        self.last_rx_rms = 0.0
        self.last_rx_db = -96.0
        self.last_rx_ft = -1
        self.started_at = time.time()

        self.echo_queue: deque[bytes] = deque(maxlen=40)
        self.recorded: List[bytes] = []
        self._lock = threading.Lock()

    def stats_dict(self) -> Dict:
        return {
            "call_id": self.call_id,
            "direction": self.direction,
            "mode": self.mode,
            "codec": f"{self.codec_name}/8000 (PT {self.codec_pt})",
            "active": self.active,
            "duration_s": round(time.time() - self.started_at, 1),
            "remote_rtp_sdp": f"{self.remote_rtp[0]}:{self.remote_rtp[1]}",
            "actual_rx_addr": f"{self.actual_rx_addr[0]}:{self.actual_rx_addr[1]}" if self.actual_rx_addr else "none",
            "tx_pkts": self.tx_pkts,
            "tx_bytes": self.tx_bytes,
            "rx_pkts": self.rx_pkts,
            "rx_bytes": self.rx_bytes,
            "rx_speech_pkts": self.rx_speech_pkts,
            "rx_silence_pkts": self.rx_silence_pkts,
            "last_rx_rms": round(self.last_rx_rms, 1),
            "last_rx_db": round(self.last_rx_db, 1),
            "last_rx_ft": self.last_rx_ft,
        }

    def start_media(self) -> None:
        if self.active:
            return
        self.active = True
        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.sock.bind(("0.0.0.0", self.local_rtp_port))
        self.sock.settimeout(0.25)
        self.server.log(
            f"[RTP] Started {self.mode.upper()} codec={self.codec_name}/8000 (PT {self.codec_pt}) "
            f"local=:{self.local_rtp_port} -> remote={self.remote_rtp[0]}:{self.remote_rtp[1]}"
        )
        threading.Thread(target=self._rx_loop, daemon=True).start()
        threading.Thread(target=self._tx_loop, daemon=True).start()

    def stop(self, reason: str = "") -> None:
        if self.stopped.is_set():
            return
        self.stopped.set()
        self.active = False
        if self.sock:
            try:
                self.sock.close()
            except OSError:
                pass
        self.server.log(
            f"[RTP] Ended ({reason}): TX={self.tx_pkts}pkts/{self.tx_bytes}B "
            f"RX={self.rx_pkts}pkts/{self.rx_bytes}B "
            f"(speech={self.rx_speech_pkts}, silence={self.rx_silence_pkts}, "
            f"last_db={self.last_rx_db:.1f}dB, rx_from={self.actual_rx_addr})"
        )

    def _send_rtp(self, payload: bytes, marker: bool = False) -> None:
        if not self.sock or self.stopped.is_set():
            return
        dest = self.actual_rx_addr or self.remote_rtp
        if not dest[0] or dest[1] <= 0:
            return
        b0 = 0x80
        b1 = (0x80 if marker else 0x00) | (self.codec_pt & 0x7F)
        hdr = struct.pack("!BBHII", b0, b1, self.seq & 0xFFFF, self.ts & 0xFFFFFFFF, self.ssrc)
        self.seq = (self.seq + 1) & 0xFFFF
        self.ts = (self.ts + 160) & 0xFFFFFFFF
        try:
            self.sock.sendto(hdr + payload, dest)
            self.tx_pkts += 1
            self.tx_bytes += len(payload)
            if self.tx_pkts in (1, 50) or self.tx_pkts % 250 == 0:
                self.server.log(f"[RTP TX #{self.tx_pkts}] -> {dest[0]}:{dest[1]} ({len(payload)}B, {self.codec_name})")
        except OSError as e:
            self.server.log(f"[RTP TX ERR] {e}")

    def _rx_loop(self) -> None:
        while not self.stopped.is_set():
            try:
                data, addr = self.sock.recvfrom(4096)  # type: ignore[union-attr]
            except socket.timeout:
                continue
            except OSError:
                return
            if len(data) < 12:
                continue
            cc = data[0] & 0x0F
            hdr_len = 12 + cc * 4
            if len(data) <= hdr_len:
                continue
            payload = data[hdr_len:]
            pt = data[1] & 0x7F

            if self.actual_rx_addr != addr:
                self.actual_rx_addr = addr
                if addr != self.remote_rtp:
                    self.server.log(f"[RTP] Symmetric latch: SDP said {self.remote_rtp}, packets arriving from {addr}")

            self.rx_pkts += 1
            self.rx_bytes += len(payload)

            # Decode audio level for instant speech vs silence diagnosis
            ft = -1
            samples: List[int] = []
            if self.codec_name == "AMR":
                ft, samples = self.server.amr.decode_rtp_payload(payload)
            elif self.codec_name == "PCMA":
                samples = [alaw_to_linear(b) for b in payload]
            elif self.codec_name == "PCMU":
                samples = [ulaw_to_linear(b) for b in payload]

            rms, db = calc_rms_db(samples) if samples else (0.0, -96.0)
            self.last_rx_rms = rms
            self.last_rx_db = db
            self.last_rx_ft = ft
            if rms >= 80.0:
                self.rx_speech_pkts += 1
            else:
                self.rx_silence_pkts += 1

            with self._lock:
                if self.mode in ("echo", "pcma"):
                    self.echo_queue.append(payload)
                elif self.mode == "record" and len(self.recorded) < 150:
                    self.recorded.append(payload)

            if self.rx_pkts in (1, 10, 50) or self.rx_pkts % 150 == 0:
                tag = "SPEECH" if rms >= 80.0 else "SILENCE"
                self.server.log(
                    f"[RTP RX #{self.rx_pkts}] from {addr[0]}:{addr[1]} pt={pt} {len(payload)}B "
                    f"ft={ft} rms={rms:.0f} ({db:.1f}dB) [{tag}]"
                )

    def _tx_loop(self) -> None:
        welcome = encode_frames(
            synth_pcm_frames([(440, 0.28, 220), (0, 0, 60), (659, 0.28, 260), (0, 0, 120)]),
            self.codec_name,
            self.server.amr,
        )
        chime = encode_frames(
            synth_pcm_frames([
                (440, 0.25, 320), (0, 0, 80),
                (554, 0.25, 320), (0, 0, 80),
                (659, 0.25, 420), (0, 0, 500),
            ]),
            self.codec_name,
            self.server.amr,
        )
        rec_start = encode_frames(synth_pcm_frames([(880, 0.30, 180), (0, 0, 80)]), self.codec_name, self.server.amr)
        rec_done = encode_frames(synth_pcm_frames([(660, 0.28, 120), (0, 0, 60), (880, 0.28, 160), (0, 0, 120)]), self.codec_name, self.server.amr)
        silence_frame = encode_frames([[0] * 160], self.codec_name, self.server.amr)[0]

        next_tick = time.monotonic()

        def sleep_tick() -> bool:
            nonlocal next_tick
            next_tick += 0.020
            rem = next_tick - time.monotonic()
            if rem > 0:
                return self.stopped.wait(rem)
            return self.stopped.is_set()

        # Welcome chime first for echo/pcma so RX path is unmistakably audible right away
        if self.mode in ("echo", "pcma"):
            for i, f in enumerate(welcome):
                if self.stopped.is_set():
                    return
                self._send_rtp(f, marker=(i == 0))
                if sleep_tick():
                    return
            self.server.log("[RTP] Welcome beep done — now echoing your voice back!")
            while not self.stopped.is_set():
                with self._lock:
                    pkt = self.echo_queue.popleft() if self.echo_queue else None
                self._send_rtp(pkt if pkt is not None else silence_frame)
                if sleep_tick():
                    return
        elif self.mode == "tone":
            idx = 0
            while not self.stopped.is_set():
                self._send_rtp(chime[idx % len(chime)], marker=(idx == 0))
                idx += 1
                if sleep_tick():
                    return
        elif self.mode == "record":
            for i, f in enumerate(rec_start):
                if self.stopped.is_set():
                    return
                self._send_rtp(f, marker=(i == 0))
                if sleep_tick():
                    return
            self.server.log("[RTP] Recording 3s of phone audio — speak now!")
            rec_deadline = time.monotonic() + 3.0
            while time.monotonic() < rec_deadline and not self.stopped.is_set():
                self._send_rtp(silence_frame)
                if sleep_tick():
                    return
            for f in rec_done:
                if self.stopped.is_set():
                    return
                self._send_rtp(f)
                if sleep_tick():
                    return
            with self._lock:
                replay = list(self.recorded)
            self.server.log(f"[RTP] Replaying {len(replay)} recorded frames in a loop!")
            if not replay:
                replay = chime
            idx = 0
            while not self.stopped.is_set():
                self._send_rtp(replay[idx % len(replay)])
                idx += 1
                if sleep_tick():
                    return


# ---------------------------------------------------------------------------
# SIP Server
# ---------------------------------------------------------------------------

class SipTestServer:
    def __init__(self, advertise_ip: str, sip_port: int, rtp_port: int, web_port: int) -> None:
        self.advertise_ip = advertise_ip
        self.sip_port = sip_port
        self.rtp_port_base = rtp_port
        self.rtp_offset = 0
        self.web_port = web_port
        self.amr = AmrNbCodec()

        self.sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        self.sock.bind(("0.0.0.0", sip_port))

        self.regs: Dict[str, Registration] = {}
        self.calls: Dict[str, CallSession] = {}
        self.logs: deque[str] = deque(maxlen=250)
        self._lock = threading.Lock()
        self.running = True

    def log(self, msg: str) -> None:
        ts = time.strftime("%H:%M:%S")
        line = f"[{ts}] {msg}"
        print(line, flush=True)
        self.logs.append(line)

    def next_rtp_port(self) -> int:
        with self._lock:
            p = self.rtp_port_base + self.rtp_offset
            self.rtp_offset = (self.rtp_offset + 2) % 40
            return p

    def active_call(self) -> Optional[CallSession]:
        with self._lock:
            for c in list(self.calls.values()):
                if not c.stopped.is_set():
                    return c
        return None

    def run(self) -> None:
        self.log(f"=== AMR SIP Test Server Ready ===")
        self.log(f"SIP UDP:   {self.advertise_ip}:{self.sip_port} (bound 0.0.0.0:{self.sip_port})")
        self.log(f"Web UI:    http://{self.advertise_ip}:{self.web_port}")
        self.log(f"AMR-NB:    {'ENABLED (libopencore-amrnb)' if self.amr.available else 'UNAVAILABLE (PCMA/PCMU fallback)'}")
        self.log("Phone Setup (Direct LAN): Host=" + self.advertise_ip + f" Port={self.sip_port} User=100 Pass=1234 Tailscale=OFF")
        self.log("Dial from phone: 1000=Echo  2000=Tone  3000=Record&Replay  4000=ForcePCMA")

        threading.Thread(target=self._web_server, daemon=True).start()
        threading.Thread(target=self._sip_loop, daemon=True).start()

        try:
            while self.running:
                time.sleep(0.5)
        except KeyboardInterrupt:
            self.log("Shutting down...")
            self.hangup_all()

    def _sip_loop(self) -> None:
        while self.running:
            try:
                raw, addr = self.sock.recvfrom(65535)
            except OSError:
                return
            try:
                self._handle_sip(raw, addr)
            except Exception as e:
                self.log(f"[SIP ERR] {e}")

    def _handle_sip(self, raw: bytes, addr: Tuple[str, int]) -> None:
        start, headers, vias, body = parse_sip_message(raw)
        if not start:
            return
        if start.startswith("SIP/2.0"):
            self._handle_response(start, headers, body, addr)
            return

        parts = start.split()
        method = parts[0].upper() if parts else ""
        ruri = parts[1] if len(parts) > 1 else ""
        call_id = headers.get("call-id", "")

        if method == "REGISTER":
            user = extract_user(headers.get("to", "")) or extract_user(headers.get("from", "")) or "100"
            expires = int(headers.get("expires", "300") or "300")
            contact = headers.get("contact", "")
            m_exp = re.search(r"expires=(\d+)", contact, re.I)
            if m_exp:
                expires = int(m_exp.group(1))
            if expires == 0:
                with self._lock:
                    self.regs.pop(user, None)
                self.log(f"[REG] Unregistered user={user} from {addr[0]}:{addr[1]}")
            else:
                target = addr  # Always prefer observed packet source IP:port (Wi-Fi NAT safe)
                with self._lock:
                    self.regs[user] = Registration(
                        user=user,
                        contact_uri=contact,
                        target_addr=target,
                        expires_at=time.time() + expires,
                    )
                self.log(f"[REG] OK user={user} from {addr[0]}:{addr[1]} expires={expires}s")
            resp = build_response(
                200, "OK", headers, vias, to_tag=f"reg{random.randint(1000,9999)}",
                contact=contact or f"<sip:{user}@{addr[0]}:{addr[1]}>",
                extra_headers=[f"Expires: {expires}"],
            )
            self.sock.sendto(resp, addr)
            return

        if method == "OPTIONS":
            self.sock.sendto(build_response(200, "OK", headers, vias, to_tag="opt"), addr)
            return

        if method == "INVITE":
            ext = extract_user(ruri) or "1000"
            mode = {"1000": "echo", "2000": "tone", "3000": "record", "4000": "pcma"}.get(ext, "echo")
            self.log(f"[SIP INVITE] from {addr[0]}:{addr[1]} ext={ext} mode={mode} call_id={call_id[:16]}")
            self.sock.sendto(build_response(100, "Trying", headers, vias, to_tag=""), addr)
            to_tag = f"srv{random.randint(10000,99999)}"
            self.sock.sendto(build_response(180, "Ringing", headers, vias, to_tag=to_tag), addr)

            sdp = parse_sdp(body)
            codec_summary = ", ".join(f"{n}/{r}(pt={p},{f})" for p, n, r, f in sdp["codecs"])
            self.log(f"[SDP IN] media={sdp['ip']}:{sdp['port']} offered=[{codec_summary}]")

            rtp_port = self.next_rtp_port()
            sdp_out, chosen = build_sdp(
                self.advertise_ip, rtp_port, sdp["codecs"],
                amr_ok=True, force_pcma=(mode == "pcma"),
            )
            if not chosen or not sdp["ip"] or sdp["port"] <= 0:
                self.log("[SIP] 488 Not Acceptable (no matching codec or SDP media)")
                self.sock.sendto(build_response(488, "Not Acceptable Here", headers, vias, to_tag=to_tag), addr)
                return

            pt, cname, cfmtp = chosen
            self.log(f"[SDP OUT] local={self.advertise_ip}:{rtp_port} chosen={cname}/8000 (pt={pt} {cfmtp})")
            session = CallSession(
                server=self,
                call_id=call_id,
                direction="OUTGOING_FROM_PHONE",
                mode=mode,
                peer_sip_addr=addr,
                remote_rtp=(sdp["ip"], sdp["port"]),
                local_rtp_port=rtp_port,
                codec_pt=pt,
                codec_name=cname,
                from_hdr=headers.get("from", ""),
                to_hdr=add_to_tag(headers.get("to", ""), to_tag),
                cseq_num=1,
            )
            with self._lock:
                self.calls[call_id] = session

            contact = f"<sip:{ext}@{self.advertise_ip}:{self.sip_port}>"
            ok = build_response(200, "OK", headers, vias, to_tag=to_tag, contact=contact, body=sdp_out)
            self.sock.sendto(ok, addr)
            session.start_media()
            return

        if method == "ACK":
            self.log(f"[SIP ACK] call_id={call_id[:16]}")
            return

        if method == "BYE":
            self.log(f"[SIP BYE] call_id={call_id[:16]}")
            with self._lock:
                session = self.calls.pop(call_id, None)
            if session:
                session.stop("remote BYE")
            self.sock.sendto(build_response(200, "OK", headers, vias, to_tag="bye"), addr)
            return

        if method == "CANCEL":
            self.log(f"[SIP CANCEL] call_id={call_id[:16]}")
            with self._lock:
                session = self.calls.pop(call_id, None)
            if session:
                session.stop("remote CANCEL")
            self.sock.sendto(build_response(200, "OK", headers, vias, to_tag="cnl"), addr)
            return

    def _handle_response(self, start: str, headers: Dict[str, str], body: str, addr: Tuple[str, int]) -> None:
        m = re.match(r"SIP/2\.0\s+(\d+)\s*(.*)", start)
        if not m:
            return
        code = int(m.group(1))
        reason = m.group(2).strip()
        call_id = headers.get("call-id", "")
        cseq = headers.get("cseq", "")
        self.log(f"[SIP RESP] {code} {reason} (cseq={cseq}, call_id={call_id[:16]})")

        if "INVITE" not in cseq.upper():
            return
        with self._lock:
            session = self.calls.get(call_id)
        if not session:
            return

        if 200 <= code < 300:
            to_hdr = headers.get("to", session.to_hdr)
            session.to_hdr = to_hdr
            contact = headers.get("contact", "")
            target_ip, target_port = extract_contact_addr(contact, addr) if contact else addr
            # Send ACK
            ack = "\r\n".join([
                f"ACK sip:{extract_user(to_hdr) or '100'}@{target_ip}:{target_port} SIP/2.0",
                f"Via: SIP/2.0/UDP {self.advertise_ip}:{self.sip_port};branch=z9hG4bKack{random.randint(10000,99999)};rport",
                f"Max-Forwards: 70",
                f"From: {session.from_hdr}",
                f"To: {to_hdr}",
                f"Call-ID: {call_id}",
                f"CSeq: {session.cseq_num} ACK",
                "Content-Length: 0",
                "", "",
            ]).encode("utf-8")
            self.sock.sendto(ack, addr)

            sdp = parse_sdp(body)
            codec_summary = ", ".join(f"{n}/{r}(pt={p},{f})" for p, n, r, f in sdp["codecs"])
            self.log(f"[SDP ANSWER] media={sdp['ip']}:{sdp['port']} [{codec_summary}]")
            if sdp["ip"] and sdp["port"] > 0 and sdp["codecs"]:
                pt, cname, _, _ = sdp["codecs"][0]
                session.remote_rtp = (sdp["ip"], sdp["port"])
                session.codec_pt = pt
                session.codec_name = cname
                session.answered = True
                session.start_media()
        elif code >= 300:
            with self._lock:
                self.calls.pop(call_id, None)
            session.stop(f"rejected {code} {reason}")

    def initiate_incoming_call(self, mode: str = "echo", user: Optional[str] = None) -> Tuple[bool, str]:
        with self._lock:
            now = time.time()
            # Prune expired
            expired = [u for u, r in self.regs.items() if r.expires_at < now]
            for u in expired:
                self.regs.pop(u, None)
            reg = self.regs.get(user) if user else (next(iter(self.regs.values()), None))
        if not reg:
            return False, "No registered phone found. Register the app to this test server first."

        self.hangup_all()

        call_id = f"test-{random.randint(100000,999999)}@{self.advertise_ip}"
        from_tag = f"f{random.randint(10000,99999)}"
        branch = f"z9hG4bK{random.randint(100000,999999)}"
        rtp_port = self.next_rtp_port()
        offer = build_offer_sdp(self.advertise_ip, rtp_port, amr_ok=(mode != "pcma"))

        from_hdr = f'"Test Server ({mode.upper()})" <sip:test@{self.advertise_ip}:{self.sip_port}>;tag={from_tag}'
        to_hdr = f"<sip:{reg.user}@{reg.target_addr[0]}:{reg.target_addr[1]}>"
        invite = "\r\n".join([
            f"INVITE sip:{reg.user}@{reg.target_addr[0]}:{reg.target_addr[1]} SIP/2.0",
            f"Via: SIP/2.0/UDP {self.advertise_ip}:{self.sip_port};branch={branch};rport",
            "Max-Forwards: 70",
            f"From: {from_hdr}",
            f"To: {to_hdr}",
            f"Call-ID: {call_id}",
            "CSeq: 1 INVITE",
            f"Contact: <sip:test@{self.advertise_ip}:{self.sip_port}>",
            "Content-Type: application/sdp",
            f"Content-Length: {len(offer.encode('utf-8'))}",
            "", offer,
        ]).encode("utf-8")

        session = CallSession(
            server=self,
            call_id=call_id,
            direction="INCOMING_TO_PHONE",
            mode=mode,
            peer_sip_addr=reg.target_addr,
            remote_rtp=("", 0),
            local_rtp_port=rtp_port,
            codec_pt=96 if mode != "pcma" else 8,
            codec_name="AMR" if mode != "pcma" else "PCMA",
            from_hdr=from_hdr,
            to_hdr=to_hdr,
            cseq_num=1,
        )
        with self._lock:
            self.calls[call_id] = session
        self.sock.sendto(invite, reg.target_addr)
        self.log(f"[SIP] Sent incoming INVITE ({mode.upper()}) to user={reg.user} @ {reg.target_addr[0]}:{reg.target_addr[1]}")
        return True, f"Calling {reg.user} at {reg.target_addr[0]}:{reg.target_addr[1]} ({mode})"

    def hangup_all(self) -> None:
        with self._lock:
            sessions = list(self.calls.values())
            self.calls.clear()
        for s in sessions:
            s.stop("hangup")
            bye = "\r\n".join([
                f"BYE sip:{extract_user(s.to_hdr) or '100'}@{s.peer_sip_addr[0]}:{s.peer_sip_addr[1]} SIP/2.0",
                f"Via: SIP/2.0/UDP {self.advertise_ip}:{self.sip_port};branch=z9hG4bKbye{random.randint(10000,99999)};rport",
                "Max-Forwards: 70",
                f"From: {s.from_hdr}",
                f"To: {s.to_hdr}",
                f"Call-ID: {s.call_id}",
                f"CSeq: {s.cseq_num + 1} BYE",
                "Content-Length: 0",
                "", "",
            ]).encode("utf-8")
            try:
                self.sock.sendto(bye, s.peer_sip_addr)
            except OSError:
                pass

    def status_dict(self) -> Dict:
        now = time.time()
        with self._lock:
            regs = [
                {
                    "user": r.user,
                    "addr": f"{r.target_addr[0]}:{r.target_addr[1]}",
                    "expires_in": max(0, int(r.expires_at - now)),
                }
                for r in self.regs.values()
                if r.expires_at >= now
            ]
        c = self.active_call()
        return {
            "server": f"{self.advertise_ip}:{self.sip_port}",
            "amr_available": self.amr.available,
            "registrations": regs,
            "active_call": c.stats_dict() if c else None,
            "logs": list(self.logs)[-80:],
        }

    def _web_server(self) -> None:
        srv_ref = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def log_message(self, fmt: str, *args) -> None:
                pass

            def _send_json(self, obj: Dict, status: int = 200) -> None:
                raw = json.dumps(obj).encode("utf-8")
                self.send_response(status)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self) -> None:
                parsed = urllib.parse.urlparse(self.path)
                qs = urllib.parse.parse_qs(parsed.query)
                if parsed.path == "/api/status":
                    self._send_json(srv_ref.status_dict())
                    return
                if parsed.path == "/api/call":
                    mode = qs.get("mode", ["echo"])[0]
                    user = qs.get("user", [None])[0]
                    ok, msg = srv_ref.initiate_incoming_call(mode=mode, user=user)
                    self._send_json({"ok": ok, "message": msg}, 200 if ok else 400)
                    return
                if parsed.path == "/api/hangup":
                    srv_ref.hangup_all()
                    self._send_json({"ok": True, "message": "Hung up"})
                    return
                # Serve compact control UI
                page = CONTROL_HTML.replace("__SERVER__", html.escape(f"{srv_ref.advertise_ip}:{srv_ref.sip_port}"))
                raw = page.encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

        httpd = http.server.ThreadingHTTPServer(("0.0.0.0", self.web_port), Handler)
        httpd.serve_forever()


CONTROL_HTML = """<!doctype html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>AMR SIP Test Server</title>
<style>
  body { background:#0a0b0d; color:#f3f4f6; font-family:system-ui,sans-serif; max-width:760px; margin:0 auto; padding:20px; }
  h1 { font-size:20px; margin:0 0 4px; }
  .sub { color:#9ca3af; font-size:13px; margin-bottom:16px; }
  .card { background:#16191f; border:1px solid #262b35; border-radius:16px; padding:16px; margin-bottom:14px; }
  .row { display:flex; flex-wrap:wrap; gap:8px; }
  button { border:0; border-radius:12px; padding:12px 16px; font-weight:600; cursor:pointer; font-size:14px; }
  .em { background:#22c55e; color:#052e16; }
  .tl { background:#14b8a6; color:#042f2e; }
  .am { background:#f59e0b; color:#451a03; }
  .rd { background:#ef4444; color:#fff; }
  .gr { background:#282d37; color:#f3f4f6; }
  pre { background:#060709; border:1px solid #262b35; border-radius:12px; padding:12px; font-size:12px; max-height:360px; overflow:auto; white-space:pre-wrap; }
  .kv { font-family:ui-monospace,monospace; font-size:13px; color:#cbd5e1; line-height:1.6; }
</style></head><body>
<h1>AMR SIP Test Server</h1>
<div class="sub">Direct LAN SIP Server: <b>__SERVER__</b> &nbsp;|&nbsp; Dial <code>1000</code> Echo, <code>2000</code> Tone, <code>3000</code> Record, <code>4000</code> PCMA</div>
<div class="card">
  <div class="row">
    <button class="em" onclick="hit('/api/call?mode=echo')">Call Phone (Echo)</button>
    <button class="tl" onclick="hit('/api/call?mode=tone')">Call Phone (Tone)</button>
    <button class="am" onclick="hit('/api/call?mode=record')">Call Phone (Record 3s)</button>
    <button class="gr" onclick="hit('/api/call?mode=pcma')">Call Phone (PCMA)</button>
    <button class="rd" onclick="hit('/api/hangup')">Hang Up</button>
  </div>
  <div id="msg" class="sub" style="margin:10px 0 0"></div>
</div>
<div class="card"><div id="status" class="kv">Loading...</div></div>
<pre id="logs"></pre>
<script>
async function hit(u){ const r=await fetch(u); const d=await r.json(); document.getElementById('msg').textContent=d.message||''; }
async function poll(){
  try {
    const r=await fetch('/api/status'); const d=await r.json();
    let s='Registered: '+(d.registrations.length?d.registrations.map(x=>x.user+' @ '+x.addr+' ('+x.expires_in+'s)').join(', '):'none');
    s+='\\nAMR-NB Codec: '+(d.amr_available?'ENABLED':'FALLBACK PCMA/PCMU');
    if(d.active_call){
      const c=d.active_call;
      s+='\\nActive Call: '+c.direction+' ['+c.mode+'] '+c.codec+' '+c.duration_s+'s';
      s+='\\n  TX: '+c.tx_pkts+' pkts / '+c.tx_bytes+' B';
      s+='\\n  RX: '+c.rx_pkts+' pkts / '+c.rx_bytes+' B  (speech='+c.rx_speech_pkts+', silence='+c.rx_silence_pkts+', last='+c.last_rx_db+' dB, ft='+c.last_rx_ft+')';
      s+='\\n  SDP remote='+c.remote_rtp_sdp+'  actual_rx='+c.actual_rx_addr;
    } else { s+='\\nActive Call: none'; }
    document.getElementById('status').textContent=s;
    const lg=document.getElementById('logs');
    lg.textContent=d.logs.join('\\n');
    lg.scrollTop=lg.scrollHeight;
  } catch(e){}
}
poll(); setInterval(poll, 1000);
</script></body></html>
"""


def main() -> None:
    parser = argparse.ArgumentParser(description="Standalone SIP + AMR-NB RTP test server")
    parser.add_argument("--advertise-ip", default=detect_lan_ip(), help="IP advertised in SIP/SDP")
    parser.add_argument("--sip-port", type=int, default=5070)
    parser.add_argument("--rtp-port", type=int, default=40100)
    parser.add_argument("--web-port", type=int, default=5071)
    args = parser.parse_args()
    SipTestServer(args.advertise_ip, args.sip_port, args.rtp_port, args.web_port).run()


if __name__ == "__main__":
    main()
