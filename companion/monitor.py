"""Private, read-only Tailscale telemetry and local off-only automations."""
import datetime as dt
import ipaddress
import json
import logging
import os
from pathlib import Path
import sqlite3
import subprocess
import threading
import time
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from radio import Radio

CONFIG = Path.home()/'.config/caldo/home.json'
STATE = Path.home()/'.local/state/caldo'
DB = STATE/'history.db'
POWER, DISPLAY, SOUND = 'D03102', 'D03105', 'D03130'
TAIL = ipaddress.ip_network('100.64.0.0/10')


def settings():
    c = json.loads(CONFIG.read_text())
    for name in ['listen', 'peer']:
        assert ipaddress.ip_address(c[name]) in TAIL
    if c.get('phone_vpn'):
        assert ipaddress.ip_address(c['phone_vpn']).is_private
    if not (0 <= c['minutes'] <= 720 and 0 <= c['away'] <= 120 and
            0 <= c['drop'] <= 10 and 0 <= c['rate'] <= 10):
        raise ValueError('Check monitoring configuration')
    return c


def watts(row):
    if not row['on']: return 2
    if row['mode'] == 'Fan': return 8
    if row['temp'] >= 37: return 2
    if row['mode'] == 'Low': return 1200
    if row['mode'] == 'High': return 2000
    if row['temp'] >= row['target']: return 2
    return 1600  # midpoint of the two heating levels, not measured power


def kwh(rows):
    return sum(a['watts'] * (b['ts']-a['ts']) / 3600000
               for a,b in zip(rows,rows[1:]) if 0 < b['ts']-a['ts'] <= 120)


# Right after a start the fan pulls cool air past the sensor and the reading dips,
# so the open-window check only counts readings from 10 minutes after the start.
SETTLE = 600


def stop_reason(c, row, started, seen, recent):
    if not row['on']: return ''
    now = row['ts']
    if c['minutes'] and now-started >= 60*c['minutes']: return 'Runtime limit'
    if c['away'] and now-seen >= 60*c['away']: return 'Phone away'
    if row['mode'] != 'Fan' and c['drop'] and any(
            x['ts'] >= max(started+SETTLE,now-300) and x['temp']-row['temp'] >= c['drop']
            for x in recent):
        return 'Temperature drop'
    return ''


def chart(rows, bucket=300):
    """Up to three points per bucket: the lowest, the highest and the last, in time order.
    Keeping only the last point hid short dips and peaks."""
    groups = {}
    for r in rows: groups.setdefault(r['ts']//bucket, []).append(r)
    out = []
    for key in sorted(groups):
        g = groups[key]
        keep = {id(min(g,key=lambda r:r['temp'])), id(max(g,key=lambda r:r['temp'])), id(g[-1])}
        out += [[r['ts'],r['temp']] for r in g if id(r) in keep]
    return out


def night(c,hour):
    start,end = c['night_start'],c['night_end']
    return (hour >= start or hour < end) if start>end else start<=hour<end


def reachable(address):
    return subprocess.run(['ping','-n','-c','1','-W','2',address],stdout=subprocess.DEVNULL).returncode == 0


def present(c):
    """The phone is home on the LAN, or connected through the home VPN.
    A phone on the VPN can turn the heater off itself, so it is not away."""
    return on_lan(c) or bool(c.get('phone_vpn')) and reachable(c['phone_vpn'])


def on_lan(c):
    address = c['phone']
    # Use the known phone only. A matching neighbor on a new lease takes priority.
    cache = subprocess.check_output(['ip','-4','neigh','show'],text=True)
    for line in cache.splitlines():
        if c['phone_mac'] in line.lower() and 'REACHABLE' in line:
            address = line.split()[0]
            break
    if not reachable(address):
        return False
    return c['phone_mac'] in subprocess.check_output(['ip','neigh','show',address],text=True).lower()


class Monitor:
    def __init__(self):
        self.lock = threading.Lock()
        self.latest = None
        self.last_push = 0
        self.health = 0
        self.reason = ''
        self.db = sqlite3.connect(DB,check_same_thread=False)
        self.db.execute('CREATE TABLE IF NOT EXISTS samples (ts INTEGER PRIMARY KEY, payload TEXT)')
        self.db.execute('CREATE TABLE IF NOT EXISTS events (ts INTEGER PRIMARY KEY, reason TEXT)')
        self.persist = STATE/'state.json'
        self.state = json.loads(self.persist.read_text()) if self.persist.exists() else {}
        self.seen = int(time.time())
        self.recent = []

    def store(self):
        tmp = self.persist.with_suffix('.tmp')
        tmp.write_text(json.dumps(self.state))
        tmp.replace(self.persist)

    def report(self, d):
        now = int(time.time())
        mode = 'Fan' if d['D0310A']==1 else {66:'Low',65:'High'}.get(d['D0310C'],'Auto')
        row = dict(ts=now, temp=d['D03224']/10, target=d['D0310E'], on=d[POWER]==1,
                   mode=mode, display=d[DISPLAY], sound=d[SOUND], cloud=d.get('ConnectType','Unknown'))
        row['watts'] = watts(row)
        if not -30 <= row['temp'] <= 70: return
        with self.lock:
            self.latest = row
            self.last_push = self.health = now
            self.save(now)

    def save(self, now):
        sample = dict(self.latest,ts=now)
        self.db.execute('INSERT OR REPLACE INTO samples VALUES(?,?)',(now,json.dumps(sample)))
        self.db.execute('DELETE FROM samples WHERE ts<?',(now-31*86400,))
        self.db.commit()
        self.recent = [x for x in self.recent if now-x['ts']<=300]+[sample]

    def snapshot(self):
        c = settings()
        now = int(time.time())
        day = int(dt.datetime.now().replace(hour=0,minute=0,second=0,microsecond=0).timestamp())
        with self.lock:
            data = [json.loads(x[0]) for x in self.db.execute(
                'SELECT payload FROM samples WHERE ts>=? ORDER BY ts',(now-86400,))]
            event = self.db.execute('SELECT ts,reason FROM events ORDER BY ts DESC LIMIT 1').fetchone()
            latest = self.latest
        return dict(now=now,lastPush=self.last_push,health=self.health,latest=latest,
                    history=chart(data),today=kwh([x for x in data if x['ts']>=day]),
                    lastDay=kwh(data),event=event,phoneSeen=self.seen,
                    **{k:c[k] for k in ('rate','minutes','away','drop','night_start','night_end')})

    def tick(self, r, c):
        now = int(time.time())
        if present(c): self.seen = now
        if not self.latest or now-self.health>100: return
        with self.lock: self.save(now)
        row = dict(self.latest,ts=now)
        if row['on']: self.state.setdefault('started',now)
        else: self.state.pop('started',None)
        reason = stop_reason(c,row,self.state.get('started',now),self.seen,self.recent)
        if reason:
            r.set({POWER:0})
            r.wait(2)
            with self.lock:
                result = reason if not self.latest['on'] else reason+' (unconfirmed)'
                self.db.execute('INSERT OR REPLACE INTO events VALUES(?,?)',(now,result))
                self.db.commit()
            logging.info('Off request: %s',result)
        quiet = night(c,dt.datetime.now().hour)
        if quiet and 'restore' not in self.state:
            self.state['restore'] = {DISPLAY:row['display'], SOUND:row['sound']}
            self.store()
        if quiet and (row['sound'] or row['display']):
            r.set({SOUND:0, DISPLAY:0})
        if not quiet and 'restore' in self.state:
            r.set(self.state['restore'])
            self.state.pop('restore')
        self.state['display'] = self.latest['display']
        self.store()

    def loop(self):
        failures = 0
        while True:
            radio = None
            try:
                c = settings()
                radio = Radio(c['heater'],c['identity'],self.report)
                radio.refresh(self.state.get('display',100))
                if radio.last is None: raise TimeoutError('No initial status')
                failures = 0
                next_tick = 0
                while True:
                    radio.wait(3)
                    now = int(time.time())
                    if now < next_tick: continue
                    next_tick = now+30
                    c = settings()
                    info = json.loads(radio.ask('info'))
                    if info['device_id'] != c['identity']: raise ValueError('Identity mismatch')
                    self.health = now
                    # Re-register after another controller may have taken the observation.
                    radio.observe()
                    if now-self.last_push > 900:
                        radio.last = None
                        radio.refresh(self.state.get('display',100))
                        if radio.last is None: raise TimeoutError('No new status')
                    self.tick(radio,c)
            except Exception as exc:
                logging.warning('Reconnecting after %s',type(exc).__name__)
                self.health = 0
                failures += 1
                time.sleep(min(300,10*failures))
            finally:
                if radio: radio.socket.close()


class Handler(BaseHTTPRequestHandler):
    def log_message(self,*args): pass
    def do_GET(self):
        if self.path!='/v1/status' or self.client_address[0] != self.server.peer:
            self.send_error(403)
            return
        payload = json.dumps(self.server.monitor.snapshot(),separators=(',',':')).encode()
        self.send_response(200)
        self.send_header('Content-Type','application/json')
        self.send_header('Cache-Control','no-store')
        self.send_header('Content-Length',str(len(payload)))
        self.end_headers()
        self.wfile.write(payload)


def main():
    os.umask(0o077)
    logging.basicConfig(level=logging.INFO)
    STATE.mkdir(parents=True,exist_ok=True)
    monitor = Monitor()
    def serve():
        while True:
            try:
                c = settings()
                with ThreadingHTTPServer((c['listen'],18741),Handler) as server:
                    server.peer,server.monitor = c['peer'],monitor
                    server.serve_forever()
            except OSError:
                time.sleep(20)
    threading.Thread(target=serve,daemon=True).start()
    monitor.loop()


if __name__ == '__main__':
    main()
