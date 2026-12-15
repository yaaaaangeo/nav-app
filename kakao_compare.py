import http.server, json, urllib.parse, urllib.request, urllib.error, getpass, pathlib

ROOT = pathlib.Path(__file__).resolve().parent
KEY = getpass.getpass('Kakao REST API key (input is hidden): ').strip()
if not KEY:
    raise SystemExit('Key is required.')
class Handler(http.server.BaseHTTPRequestHandler):
    def do_GET(self):
        u = urllib.parse.urlsplit(self.path)
        if u.path == '/':
            body = (ROOT / 'kakao-compare.html').read_bytes(); self.send_response(200); self.send_header('Content-Type','text/html; charset=utf-8'); self.send_header('Cache-Control','no-store'); self.end_headers(); self.wfile.write(body); return
        if u.path == '/routes':
            body = (ROOT / 'routes.json').read_bytes(); self.send_response(200); self.send_header('Content-Type','application/json'); self.end_headers(); self.wfile.write(body); return
        if u.path != '/api/route': self.send_error(404); return
        if self.headers.get('Sec-Fetch-Site') not in (None,'same-origin'): self.send_error(403); return
        q=urllib.parse.parse_qs(u.query)
        try:
            points=[]
            for name in ('origin','destination'):
                value=q[name][0]; lon,lat=map(float,value.split(','))
                if not (124 <= lon <= 132 and 33 <= lat <= 39): raise ValueError()
                points.append(value)
            query=urllib.parse.urlencode({'origin':points[0],'destination':points[1],'summary':'false','priority':'RECOMMEND'})
            req=urllib.request.Request('https://apis-navi.kakaomobility.com/v1/directions?'+query,headers={'Authorization':'KakaoAK '+KEY})
            with urllib.request.urlopen(req,timeout=20) as res: body=res.read(); status=res.status
        except (KeyError, ValueError, IndexError): self.send_error(400); return
        except urllib.error.HTTPError as e: status=e.code; body=json.dumps({'error':'Kakao API HTTP '+str(status)}).encode()
        except Exception: status=502; body=b'{"error":"Kakao API connection failed"}'
        self.send_response(status); self.send_header('Content-Type','application/json; charset=utf-8'); self.send_header('Cache-Control','no-store'); self.end_headers(); self.wfile.write(body)
    def log_message(self, format, *args): pass
print('Open http://127.0.0.1:8765/ in your browser. Press Ctrl+C to stop.')
http.server.ThreadingHTTPServer(('127.0.0.1',8765),Handler).serve_forever()
