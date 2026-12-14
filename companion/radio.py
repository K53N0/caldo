"""One local CX5120 observer. Only off, display and sound writes are allowed."""
import json
import secrets
import socket
import time
from cipher import EncryptionContext


class Radio:
    def __init__(self, address, identity, report):
        self.socket = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        self.socket.connect((address, 5683))
        self.crypt = EncryptionContext()
        self.report = report
        self.last = None
        self.subscription = b''
        info = json.loads(self.ask('info'))
        if info.get('modelid') != 'CX5120/11' or info.get('device_id') != identity:
            raise ValueError('Different device')

    def request(self, path, body='', observe=False):
        token = secrets.token_bytes(4)
        head = bytes([0x44, 2 if body else 1]) + secrets.token_bytes(2) + token
        options = (b'\x60\x53' if observe else b'\xb3') + b'sys\x03dev'
        self.socket.send(head + options + bytes([len(path)]) + path.encode() +
                         (b'\xff' + body.encode() if body else b''))
        return token

    def wait(self, seconds, match=None):
        end = time.monotonic() + seconds
        while time.monotonic() < end:
            self.socket.settimeout(max(.01, end - time.monotonic()))
            try:
                raw = self.socket.recv(8192)
            except TimeoutError:
                break
            if len(raw) < 9 or raw[0] & 15 != 4 or raw[1] >> 5 != 2:
                continue
            if raw[0] & 48 == 0:
                self.socket.send(b'\x60\0' + raw[2:4])
            payload = raw[8:].partition(b'\xff')[2].decode()
            if raw[4:8] == match:
                return payload
            if raw[4:8] == self.subscription:
                fields = json.loads(self.crypt.decrypt(payload))['state']['reported']
                if fields.get('D01S05') == 'CX5120/11' and 'D03102' in fields:
                    self.last = fields
                    self.report(fields)
                    if match is None:
                        return
        if match:
            raise TimeoutError('No CoAP reply')

    def ask(self, path, payload=''):
        return self.wait(3, self.request(path, payload))

    def observe(self):
        self.subscription = self.request('status', observe=True)

    def set(self, changes):
        allowed = {'D03102': (0,), 'D03105': (0, 100), 'D03130': (0, 100)}
        if not changes or not all(v in allowed.get(k, ()) for k,v in changes.items()):
            raise ValueError('Unsupported write')
        self.crypt.set_client_key(self.ask('sync', secrets.token_hex(4).upper()))
        data = dict(CommandType='app', DeviceId='', EnduserId='', **changes)
        body = self.crypt.encrypt(json.dumps({'state': {'desired': data}}))
        if json.loads(self.ask('control', body)).get('status') != 'success':
            raise IOError('Command declined')

    def refresh(self, light):
        self.observe()
        self.wait(2.1)
        if self.last is not None:
            return
        try:
            self.set({'D03105': 100-light})
            self.wait(.55)
        finally:
            self.set({'D03105': light})
        self.wait(1.5)
