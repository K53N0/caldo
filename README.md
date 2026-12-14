# Caldo

A local Android remote for the Philips CX5120/11 heater. Tested with firmware 0.4.9 and Wi-Fi firmware AWS_Philips_AIR@86.1. Caldo talks to the heater directly over CoAP: no cloud sign-in, no relay, no PC. The heater's own firmware may still contact Philips.

<p>
  <img src="docs/main.png" width="270" alt="Caldo remote: room temperature, target, modes and settings">
  <img src="docs/timer.png" width="270" alt="Heat timer: heating to 22°C, off at 22:29">
</p>

## Connecting

Caldo reaches the heater in two ways:

- on the home Wi-Fi, when the phone's address is in the heater's subnet;
- away from home, through a VPN to the home network (for example WireGuard on the router) that has an explicit route to the heater's address. A VPN with only a default route is not trusted, and neither is a mesh VPN without a route to the LAN.

The first connection must happen on Wi-Fi: Caldo then pins the heater's device ID and only talks to that device. Over a VPN it uses the saved address only, because multicast discovery does not cross a tunnel. Tap the connection pill to open Settings and change the address. If the heater is replaced, remove it in Settings and add the new one.

This firmware sends status only after a change. When no status arrives, Caldo briefly toggles the display brightness and restores it. This can beep. Heat and power are never used for a refresh.

## Several heaters

Settings, then "Add another heater", adds a second heater: give it a name, enter its address on home Wi-Fi and Caldo pairs it like the first. Each heater keeps its own address, pairing, timer and history. Tap the name under "Caldo" to switch between them. The widget and the Quick Settings tile show the heater picked in the app. The widget's off button, and the off broadcast from other apps, turn off every paired heater. The same heater can't be added twice.

## Units and price

Temperatures follow the phone's region: °F in the United States and the few other places that use it, °C elsewhere. Settings has a switch to override it. The heater itself works in whole °C, so in °F the target moves by 1 or 2 degrees per step.

Settings also holds the price per kWh. Use the price from your electricity bill, taxes included. Amounts show in the phone's currency.

## Using the remote

The large reading is the room temperature. In standby, pick Auto with a target, or Low, High or Fan, tap Start and confirm. The start dialog also sets an automatic off (2 hours by default, or never). While running, changes apply immediately. The displayed mode and switches come from the heater's own reports. If a change is unconfirmed, check the heater before repeating it.

## Heat timer

The Heat timer row starts heating now or at a chosen time, at an Auto target, for a number of minutes, then turns the heater off.

- A planned start never heats by itself. At the chosen time a notification asks to start. Start requires the phone to be unlocked, and the countdown runs from that moment. Unconfirmed prompts expire after 30 minutes.
- The end of a timer is an exact alarm on the phone. Caldo sends off, waits for the heater to report it off, and retries after 1, 3 and 10 minutes if it can't reach it. The notification says whether the off was confirmed or the heater was unreachable.
- Any earlier off wins: the button, the widget, another app or the heater's own panel ends the timer, and the timer never turns heat back on.
- Timers survive reboots, app updates and time zone changes. A timer that should have ended while the phone was off turns the heater off at boot.

The phone sends the off command, so at the end of a timer it needs a way home: home Wi-Fi or the VPN. If the phone is off or offline, the heater keeps running until the phone can reach it again.

## Other apps

Caldo accepts an off-only ordered broadcast, `it.caldo.OFF` to `it.caldo.OffReceiver`, from one app whose signing certificate SHA-256 is set at build time. The sender must share its identity (Android 14+). It turns off every paired heater and reports the worst outcome. The result code is `RESULT_OK` when every heater reported off, `1` when a command was accepted but no report arrived, and `RESULT_CANCELED` when a heater was unreachable. The result data names the route, `Wi-Fi` or `VPN`.

## History and energy

Caldo keeps the readings it sees for 31 days on the phone and shows a 24-hour chart and an estimated cost for today. The estimate counts time seen heating at the model's rated power, so it is an upper bound. The optional home monitor in `companion/` keeps a continuous log and its own stop rules; Caldo shows its data instead when the monitor is reachable. The monitor watches one heater, the first one in Caldo. Setup and rules are in [companion/README.md](companion/README.md).

## Build

Use JDK 17 and the Android 36 SDK, with `sdk.dir` in `local.properties`.

```sh
./gradlew :app:testDebugUnitTest :app:assembleRelease
adb install -r app/build/outputs/apk/release/app-release.apk
```

Personal defaults are read at build time from `~/.config/caldo/` if present: `home.json` (first heater's address, monitor address, default electricity price; see [companion/home.example.json](companion/home.example.json)) and `trusted-signer` (the SHA-256 of the app allowed to send off). Build without them with `-Pcaldo.private=none`, or use another directory with `-Pcaldo.private=/path`. The release signing key is read from `~/.android/caldo-release.properties`; without it the release build is unsigned.

## Wi-Fi setup after a heater reset

`tools/pair.py` sends the heater's encrypted setup exchange from a Linux PC with NetworkManager, without the Philips app or a cloud account. Hold the running heater's power button for three seconds until it beeps, then run `uv run tools/pair.py` near the heater. It creates a temporary Wi-Fi profile for the heater's setup network and removes it on exit. The setup network is open, and the model and radio checks are not cryptographic proof of identity, so use it only with your own device in a trusted place. Test it without a heater: `uv run --with pycryptodomex==3.24.2 python -m unittest tools.test_pair`.

## Protocol credits

The Kotlin client adapts [aioairctrl](https://github.com/kongo09/aioairctrl/tree/cc28046) under its [MIT license](app/src/main/assets/aioairctrl-LICENSE.txt). Heater settings and display refresh behaviour were checked against [philips_iot_heaters](https://github.com/sntgchns/philips_iot_heaters) and [ha-philips-airpurifier](https://github.com/tinkerologie/ha-philips-airpurifier). No Philips APK or account material is included.

## License

MIT, see [LICENSE](LICENSE). The protocol code adapted from aioairctrl keeps its own MIT notice in `app/src/main/assets/aioairctrl-LICENSE.txt` and `companion/LICENSE-aioairctrl`. Caldo is not affiliated with Philips or Versuni.
