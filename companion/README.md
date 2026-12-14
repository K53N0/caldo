# Caldo home monitor

An optional service for an always-on Linux machine on the same network as the heater. Caldo works without it. The monitor adds what a phone can't do while it is away or asleep:

- a continuous log of the heater's reports, kept 31 days, with a 24-hour chart and an energy estimate;
- stop rules that run even when the phone is off or offline;
- a status endpoint that Caldo reads over Tailscale and shows under History.

It can only turn the heater off, change the display and the sound. It never turns heat on.

## Stop rules

| Rule | Key | Default | What it does |
|---|---|---|---|
| Runtime limit | `minutes` | 120 | Off after this many minutes on. 0 disables it. |
| Phone away | `away` | 10 | Off when the phone has not been seen for this many minutes. 0 disables it. |
| Temperature drop | `drop` | 2 | Off when the room drops this many °C within 5 minutes, as with an open window. Readings in the first 10 minutes after a start are ignored, because the fan pulls cool air past the sensor. 0 disables it. |
| Quiet hours | `night_start`, `night_end` | 23, 7 | Not a stop rule: in this window the monitor turns the heater's display and sound off, then restores them as they were. |

The stop rules send off only while the heater is on, and log the reason.

The phone counts as present when it answers on the home network at `phone` with the MAC `phone_mac`, or, if `phone_vpn` is set, when it answers on that address through a VPN to the home network. Ping can miss a sleeping phone, so the away rule can fire while you are home: raise `away` or set it to 0 if that happens.

## Config

The monitor, the Android build and the Wi-Fi setup tool share one private file, `~/.config/caldo/home.json`. It stays outside the repository. Start from [home.example.json](home.example.json).

| Key | Used by | Meaning |
|---|---|---|
| `heater` | monitor, app build | The heater's address on the home network. Reserve it in the router's DHCP. |
| `identity` | monitor | The heater's `device_id`, as Caldo shows it after pairing. The monitor refuses any other device. |
| `listen`, `peer` | monitor, app build | This machine's and the phone's Tailscale addresses (100.64.0.0/10). The status endpoint listens only on `listen`, port 18741, and answers only `peer`. |
| `phone`, `phone_mac` | monitor | The phone on the home network, for the away rule. |
| `phone_vpn` | monitor | Optional. The phone's address inside a VPN to the home network, such as a WireGuard tunnel on the router. |
| `minutes`, `away`, `drop`, `night_start`, `night_end` | monitor | See the stop rules. |
| `rate` | monitor, app build | Electricity price in €/kWh, for the estimates. |
| `adapter`, `wifi_profile`, `setup_radio` | `tools/pair.py` | Only for Wi-Fi setup after a heater reset. |

## Install and update

Needs Linux with systemd, Python 3 and, for the History screen in Caldo, Tailscale on this machine and on the phone. Fill in the config first, then run from this folder:

```sh
./install.sh
```

The script copies the monitor to `~/.local/share/caldo/companion`, creates a venv in `~/.local/share/caldo/venv`, installs `requirements.txt`, and enables `caldo-monitor.service` as a user service. Run it again after pulling changes. It never touches the config. To keep the service running while you are logged out, enable lingering as the script suggests.

Check it with `systemctl --user status caldo-monitor` and `journalctl --user -u caldo-monitor`. Data lives in `~/.local/state/caldo/history.db`.

To remove it:

```sh
systemctl --user disable --now caldo-monitor
rm ~/.config/systemd/user/caldo-monitor.service
rm -r ~/.local/share/caldo/companion
```

## Tests

```sh
~/.local/share/caldo/venv/bin/python -m unittest test_monitor
```

## Limits

- The monitor depends on this machine being awake and on the network, and on the heater keeping its address.
- Energy figures are estimated from mode and target, not metered.
- The rules see the heater only through its own reports. If the heater stops reporting, the monitor can't tell whether it is on.

The encryption in `cipher.py` and the CoAP exchange in `radio.py` adapt [aioairctrl](https://github.com/kongo09/aioairctrl) under its MIT license, see [LICENSE-aioairctrl](LICENSE-aioairctrl).
