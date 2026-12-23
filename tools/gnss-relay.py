#!/usr/bin/env python3
"""
정밀 GNSS 중계기 — 로깅 PC 에서 돌려 태블릿(nav-app)에 NMEA 를 넘긴다. 파이썬 3 기본 모듈만 쓴다.

받는 곳 (하나):
  --from-tcp 192.168.1.10:3001   수신기 TCP 출력 (NovAtel ICOM 포트, Septentrio IPS 포트 등)
  --from-udp 3002                 수신기나 로깅 프로그램이 UDP 로 보내는 NMEA
  --from-serial COM5[:115200]     수신기 시리얼 포트 (pyserial 이 있어야 한다)
  --simulate                      차 없이 시험 — 강남 일대를 도는 가짜 RTK 고정 위치(GGA+RMC+GST, 10Hz)

보내는 곳 (하나 이상):
  --to-udp 192.168.1.50:10110     태블릿 주소(또는 방송 주소 192.168.1.255)로 UDP — 앱 설정 udp:10110
  --serve 5017                    TCP 서버 — 앱 설정 tcp:<로깅 PC 주소>:5017 (여러 태블릿이 붙어도 된다)

수신기에서 내보낼 문장: GGA(필수), RMC(속도·방향), GST(정확도, 있으면 더 정확). 10Hz 권장.
  NovAtel  : LOG ICOM1 GPGGA ONTIME 0.1 / LOG ICOM1 GPRMC ONTIME 0.1 / LOG ICOM1 GPGST ONTIME 0.1
  Septentrio: 웹 UI > NMEA/SBF Out > 새 NMEA 출력 (IP 서버 포트, GGA+RMC+GST, 100 msec)

예) PC 에서 시험:  python tools/gnss-relay.py --simulate --serve 5017
                   adb reverse tcp:5017 tcp:5017   → 앱 관리자 메뉴 📡 정밀 GNSS 연결에 tcp:127.0.0.1:5017
"""
import argparse
import math
import socket
import sys
import threading
import time
from datetime import datetime, timezone


def checksum(body: str) -> str:
    c = 0
    for ch in body:
        c ^= ord(ch)
    return f"${body}*{c:02X}\r\n"


def nmea_coord(v: float, lat: bool) -> tuple:
    hemi = ('N' if v >= 0 else 'S') if lat else ('E' if v >= 0 else 'W')
    v = abs(v)
    d = int(v)
    m = (v - d) * 60
    return (f"{d:02d}{m:010.7f}" if lat else f"{d:03d}{m:010.7f}"), hemi


def sentences(lat, lng, speed_ms, course):
    now = datetime.now(timezone.utc)
    hms = now.strftime("%H%M%S.") + f"{now.microsecond // 10000:02d}"
    la, ns = nmea_coord(lat, True)
    lo, ew = nmea_coord(lng, False)
    return [checksum(f"GPGGA,{hms},{la},{ns},{lo},{ew},4,22,0.6,35.120,M,25.500,M,1.0,0001"),
            checksum(f"GPRMC,{hms},A,{la},{ns},{lo},{ew},{speed_ms * 1.943844:.2f},{course:.1f},{now.strftime('%d%m%y')},,,R"),
            checksum(f"GPGST,{hms},0.02,0.015,0.012,0.0,0.014,0.013,0.030")]


def simulate_route(start, route_file, kmh):
    """시험용: start 에 서 있다가 route_file([[위도,경도],...])이 생기면 그 길을 따라 kmh 로 달린다 (RTK 고정, 10Hz)"""
    import json
    import os
    lat, lng = start
    log(f"출발점 {lat:.6f},{lng:.6f} 에 서 있음 — {route_file} 이 생기면 출발")
    while not os.path.exists(route_file):
        yield from sentences(lat, lng, 0.0, 0.0)
        time.sleep(0.1)
    pts = json.load(open(route_file, encoding="utf-8"))
    log(f"경로 {len(pts)}점 — 시속 {kmh}km 로 출발")
    speed = kmh / 3.6
    for (a_lat, a_lng), (b_lat, b_lng) in zip(pts, pts[1:]):
        dy = (b_lat - a_lat) * 111320
        dx = (b_lng - a_lng) * 111320 * math.cos(math.radians(a_lat))
        length = math.hypot(dx, dy)
        if length < 0.01:
            continue
        course = (math.degrees(math.atan2(dx, dy)) + 360) % 360
        t = 0.0
        while t * speed < length:
            f = t * speed / length
            lat, lng = a_lat + (b_lat - a_lat) * f, a_lng + (b_lng - a_lng) * f
            yield from sentences(lat, lng, speed, course)
            time.sleep(0.1)
            t += 0.1
    log("경로 끝 — 도착점에 서 있음")
    while True:
        yield from sentences(lat, lng, 0.0, 0.0)
        time.sleep(0.1)


def simulate():
    """강남역 근처 사각형(약 400m × 300m)을 시속 30km 로 돈다 — RTK 고정(4), 위성 22개, 정확도 2cm"""
    corners = [(37.49790, 127.02760), (37.50150, 127.02560), (37.50290, 127.02880), (37.49930, 127.03080)]
    speed = 30 / 3.6
    seg, t_in_seg = 0, 0.0
    while True:
        a, b = corners[seg], corners[(seg + 1) % len(corners)]
        dy = (b[0] - a[0]) * 111320
        dx = (b[1] - a[1]) * 111320 * math.cos(math.radians(a[0]))
        length = math.hypot(dx, dy)
        f = min(1.0, t_in_seg * speed / length)
        lat, lng = a[0] + (b[0] - a[0]) * f, a[1] + (b[1] - a[1]) * f
        course = (math.degrees(math.atan2(dx, dy)) + 360) % 360
        now = datetime.now(timezone.utc)
        hms = now.strftime("%H%M%S.") + f"{now.microsecond // 10000:02d}"
        la, ns = nmea_coord(lat, True)
        lo, ew = nmea_coord(lng, False)
        yield checksum(f"GPGGA,{hms},{la},{ns},{lo},{ew},4,22,0.6,35.120,M,25.500,M,1.0,0001")
        yield checksum(f"GPRMC,{hms},A,{la},{ns},{lo},{ew},{speed * 1.943844:.2f},{course:.1f},{now.strftime('%d%m%y')},,,R")
        yield checksum(f"GPGST,{hms},0.02,0.015,0.012,0.0,0.014,0.013,0.030")
        time.sleep(0.1)
        t_in_seg += 0.1
        if f >= 1.0:
            seg, t_in_seg = (seg + 1) % len(corners), 0.0


def lines_from_tcp(addr):
    host, port = addr.rsplit(':', 1)
    while True:
        try:
            with socket.create_connection((host, int(port)), timeout=5) as s:
                s.settimeout(10)
                log(f"수신기 TCP {addr} 연결됨")
                buf = b""
                while True:
                    chunk = s.recv(4096)
                    if not chunk:
                        raise ConnectionError("수신기가 연결을 끊음")
                    buf += chunk
                    *done, buf = buf.split(b"\n")
                    for ln in done:
                        yield ln.decode('ascii', 'ignore').strip() + "\r\n"
        except Exception as e:  # noqa: BLE001 — 끊기면 3초 뒤 다시
            log(f"수신기 TCP {addr}: {e} — 3초 뒤 다시 연결")
            time.sleep(3)


def lines_from_udp(port):
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    s.bind(("0.0.0.0", int(port)))
    log(f"UDP {port} 수신 대기")
    while True:
        data, _ = s.recvfrom(65535)
        for ln in data.decode('ascii', 'ignore').splitlines():
            if ln.strip():
                yield ln.strip() + "\r\n"


def lines_from_serial(spec):
    try:
        import serial  # type: ignore
    except ImportError:
        sys.exit("시리얼은 pyserial 이 필요합니다: pip install pyserial")
    port, _, baud = spec.partition(':')
    with serial.Serial(port, int(baud or 115200), timeout=2) as ser:
        log(f"시리얼 {port} 열림")
        while True:
            ln = ser.readline().decode('ascii', 'ignore').strip()
            if ln:
                yield ln + "\r\n"


class TcpServer:
    """접속한 태블릿마다 같은 NMEA 를 보낸다"""

    def __init__(self, port):
        self.clients = []
        self.lock = threading.Lock()
        srv = socket.socket(socket.AF_INET, socket.SOCK_STREAM)
        srv.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
        srv.bind(("0.0.0.0", int(port)))
        srv.listen()
        log(f"TCP 서버 {port} 대기 — 앱 설정 tcp:<이 PC 주소>:{port}")
        threading.Thread(target=self._accept, args=(srv,), daemon=True).start()

    def _accept(self, srv):
        while True:
            c, addr = srv.accept()
            c.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
            log(f"태블릿 접속 {addr[0]}:{addr[1]}")
            with self.lock:
                self.clients.append(c)

    def send(self, data: bytes):
        with self.lock:
            for c in list(self.clients):
                try:
                    c.sendall(data)
                except OSError:
                    log("태블릿 연결 끊김")
                    self.clients.remove(c)
                    c.close()


def log(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


def main():
    # 한글 Windows 콘솔(cp949)에서 '—' 같은 글자로 멈추지 않게
    for stream in (sys.stdout, sys.stderr):
        try:
            stream.reconfigure(errors="replace")
        except (AttributeError, ValueError):
            pass
    p = argparse.ArgumentParser(description="정밀 GNSS NMEA 를 태블릿(nav-app)으로 중계")
    src = p.add_mutually_exclusive_group(required=True)
    src.add_argument("--from-tcp")
    src.add_argument("--from-udp")
    src.add_argument("--from-serial")
    src.add_argument("--simulate", action="store_true")
    src.add_argument("--simulate-route", metavar="파일", help="시험용: --start 에 서 있다가 이 파일([[위도,경도],...])이 생기면 따라 달린다")
    p.add_argument("--start", help="--simulate-route 출발점 위도,경도")
    p.add_argument("--kmh", type=float, default=40)
    p.add_argument("--to-udp", action="append", default=[], help="주소:포트 (여러 번 줄 수 있다)")
    p.add_argument("--serve", help="TCP 서버 포트")
    p.add_argument("--stop-after", type=float, help="시험용: 이 초만큼 보낸 뒤 멈춘다 (끊김 → 태블릿 GPS 전환 확인)")
    a = p.parse_args()
    if not a.to_udp and not a.serve:
        p.error("--to-udp 나 --serve 중 하나는 있어야 합니다")

    if a.simulate_route and not a.start:
        p.error("--simulate-route 는 --start 위도,경도 가 필요합니다")
    lines = (simulate_route(tuple(map(float, a.start.split(","))), a.simulate_route, a.kmh) if a.simulate_route
             else simulate() if a.simulate else lines_from_tcp(a.from_tcp) if a.from_tcp
             else lines_from_udp(a.from_udp) if a.from_udp else lines_from_serial(a.from_serial))
    udp = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    udp.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
    targets = [(h, int(pt)) for h, pt in (t.rsplit(':', 1) for t in a.to_udp)]
    server = TcpServer(a.serve) if a.serve else None

    started, count, last_report = time.time(), 0, time.time()
    for ln in lines:
        if not ln.startswith('$'):
            continue
        data = ln.encode('ascii')
        for t in targets:
            try:
                udp.sendto(data, t)
            except OSError as e:
                log(f"UDP {t[0]}:{t[1]} 보내기 실패: {e}")
        if server:
            server.send(data)
        count += 1
        if time.time() - last_report >= 10:
            log(f"{count} 줄 보냄")
            last_report = time.time()
        if a.stop_after and time.time() - started >= a.stop_after:
            log("--stop-after 로 멈춤")
            break


if __name__ == "__main__":
    try:
        main()
    except KeyboardInterrupt:
        pass
