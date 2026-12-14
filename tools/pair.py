# /// script
# requires-python = ">=3.10"
# dependencies = ["pycryptodomex==3.24.2"]
# ///
"""Repeat the local setup for this specific CX5120 from this Linux PC."""
import hashlib
import json
import secrets
import socket
import struct
import subprocess
import time
import uuid

from Cryptodome.Cipher import AES, PKCS1_v1_5
from Cryptodome.PublicKey import RSA

from pathlib import Path
HOME_CONFIG = Path.home()/".config/caldo/home.json"
CONFIG = json.loads(HOME_CONFIG.read_text()) if HOME_CONFIG.exists() else {}
IFACE = CONFIG.get("adapter", "")
SETUP = "PHILIPS Setup"
RADIO = CONFIG.get("setup_radio", "")
HOME = CONFIG.get("wifi_profile", "")


def receive(sock):
    buf = bytearray()
    while len(buf) < 8192:
        block = sock.recv(8192)
        if not block:
            raise EOFError("Setup connection ended")
        buf.extend(block)
        try:
            return json.loads(buf.strip(b"\0\n\r "))
        except ValueError:
            continue
    raise ValueError("Invalid setup response")


def send(sock, data):
    sock.sendall(json.dumps(data, separators=(",", ":")).encode())


def session_key(sock):
    # The radio requires this legacy RSA format for its single-use pairing exchange.
    key = RSA.generate(1024)
    nonce = 1000 + secrets.randbelow(8999)
    send(sock, {"type": "config_encrypt", "random2": nonce,
                "pk": key.publickey().export_key().decode()})
    reply = receive(sock)
    raw = PKCS1_v1_5.new(key).decrypt(bytes.fromhex(reply["prekey"]), b"")
    if len(raw) != 4:
        raise ValueError("Unexpected session format")
    seed = int.from_bytes(raw, "little") + nonce + int(reply["random1"])
    return hashlib.sha256(struct.pack("<I", seed % 2**32)).digest()


def configure():
    link = subprocess.check_output(["iw", "dev", IFACE, "link"]).decode()
    if RADIO not in link.lower() or "SSID: " + SETUP not in link:
        raise ValueError("Unexpected Wi-Fi network")
    with socket.socket() as sock:
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BINDTODEVICE, IFACE.encode())
        sock.settimeout(8)
        sock.connect(("10.0.0.1", 30123))
        info = receive(sock)
        data = info["data"]
        if (info["type"], data["modelid"], data["type"], int(data["option"])) != (
                "deviceinfo", "CX5120/11", "Apollo", 119):
            raise ValueError("Heater did not match")
        send(sock, {"type": "ssid", "rssi": -75, "meta": {"message": "scan ssid", "code": 200}})
        receive(sock)
        session = session_key(sock)
        pwd = subprocess.check_output([
            "nmcli", "--show-secrets", "-g", "802-11-wireless-security.psk",
            "connection", "show", HOME
        ]).removesuffix(b"\n")
        if not pwd.isalnum() or not 8 <= len(pwd) <= 63:
            raise ValueError("Unexpected Wi-Fi profile")
        data = {"ssid": HOME, "password": pwd.decode(), "ExtraData": str(int(time.time())),
                "DeviceName": "Heater", "option": 119, "registration_id": "", "push_type": "",
                "app_id": "", "secret": "", "user_id": ""}
        raw = json.dumps(data, separators=(",", ":")).encode()
        aes = AES.new(session, AES.MODE_CBC, iv=bytes(16))
        encrypted = aes.encrypt(raw + bytes(-len(raw) % 16)).hex().upper()
        send(sock, {"type": "config", "option": 119, "data": encrypted})
        code = int(receive(sock)["meta"]["code"])
        if code != 0:
            raise RuntimeError(f"Setup returned code {code}")
        print("Configuration accepted. Check the home network in Caldo.")


def main():
    if not IFACE or not HOME or not RADIO:
        raise ValueError("Check adapter, wifi_profile and setup_radio in ~/.config/caldo/home.json")
    profile = "Caldo-" + uuid.uuid4().hex[:8]
    if subprocess.check_output(["nmcli", "-g", "GENERAL.CONNECTION", "device", "show",
                                IFACE]).strip() not in (b"", b"--"):
        raise RuntimeError("The PC Wi-Fi adapter is in use")
    subprocess.run(["nmcli", "connection", "add", "save", "no", "type", "wifi", "ifname",
                    IFACE, "con-name", profile, "ssid", SETUP, "wifi.bssid", RADIO,
                    "connection.autoconnect", "no", "ipv4.never-default", "yes",
                    "ipv4.ignore-auto-dns", "yes", "ipv4.ignore-auto-routes", "yes",
                    "ipv4.route-metric", "3000", "ipv6.method", "disabled"], check=True)
    try:
        subprocess.run(["nmcli", "--wait", "18", "connection", "up", profile], check=True)
        configure()
    finally:
        subprocess.run(["nmcli", "connection", "delete", profile], check=True)


if __name__ == "__main__":
    main()
