"""Simulate the complete encrypted setup without using Wi-Fi or reading any saved keys."""
import hashlib
import json
import struct
import unittest
from unittest.mock import patch

from Cryptodome.Cipher import AES, PKCS1_v1_5
from Cryptodome.PublicKey import RSA
from tools import pair


class FakeRadio:
    def __init__(self, model):
        self.payload = None
        self.response = {"type": "deviceinfo", "data": {"type": "Apollo", "option": 119,
                                                         "modelid": model}}

    def __enter__(self):
        return self

    def __exit__(self, *args):
        pass

    def setsockopt(self, *args):
        pass

    def settimeout(self, seconds):
        pass

    def connect(self, address):
        assert address == ("10.0.0.1", 30123)

    def recv(self, size):
        return json.dumps(self.response).encode()

    def sendall(self, buf):
        request = json.loads(buf)
        if request["type"] == "ssid":
            self.response = {"meta": {"code": 201}}
        elif request["type"] == "config_encrypt":
            public = RSA.import_key(request["pk"])
            encrypted = PKCS1_v1_5.new(public).encrypt(struct.pack("<I", 4242))
            self.response = {"prekey": encrypted.hex(), "random1": 1234}
            self.key = hashlib.sha256(struct.pack("<I", 4242 + 1234 + request["random2"])).digest()
        else:
            assert request["type"] == "config" and b"testPassword12" not in buf
            cipher = AES.new(self.key, AES.MODE_CBC, iv=bytes(16))
            self.payload = json.loads(cipher.decrypt(bytes.fromhex(request["data"])).rstrip(b"\0"))
            self.response = {"meta": {"code": 0}}


class PairTests(unittest.TestCase):
    def exercise(self, radio):
        link = f"Connected to {pair.RADIO}\nSSID: {pair.SETUP}"
        with patch.object(pair.socket, "socket", return_value=radio), patch.object(
            pair.subprocess, "check_output", side_effect=[link.encode(), b"testPassword12\n"]
        ), patch("builtins.print"):
            pair.configure()

    def test_setup(self):
        radio = FakeRadio("CX5120/11")
        self.exercise(radio)
        self.assertEqual(radio.payload["password"], "testPassword12")
        self.assertEqual(radio.payload["ssid"], pair.HOME)
        self.assertEqual(radio.payload["user_id"], "")

    def test_reject_other_model(self):
        radio = FakeRadio("CX3120")
        with self.assertRaises(ValueError):
            self.exercise(radio)
        self.assertIsNone(radio.payload)
