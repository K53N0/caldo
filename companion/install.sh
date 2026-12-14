#!/bin/sh
# Installs or updates the Caldo home monitor for the current user.
# Copies the companion to ~/.local/share/caldo/companion, keeps a venv next to it,
# and runs it as a systemd user service. The config ~/.config/caldo/home.json is never touched.
set -eu

here=$(cd "$(dirname "$0")" && pwd)
share="$HOME/.local/share/caldo"
config="$HOME/.config/caldo/home.json"
unit_dir="$HOME/.config/systemd/user"

if [ ! -f "$config" ]; then
    echo "Missing $config. Copy companion/home.example.json there and fill it in first." >&2
    exit 1
fi

mkdir -p "$share/companion" "$unit_dir"
cp "$here/cipher.py" "$here/radio.py" "$here/monitor.py" "$here/LICENSE-aioairctrl" "$share/companion/"

if [ ! -x "$share/venv/bin/python" ]; then
    python3 -m venv "$share/venv"
fi
"$share/venv/bin/python" -m pip install --quiet --requirement "$here/requirements.txt" 2>/dev/null \
    || uv pip install --quiet --python "$share/venv/bin/python" --requirement "$here/requirements.txt"

cp "$here/caldo-monitor.service" "$unit_dir/caldo-monitor.service"
systemctl --user daemon-reload
systemctl --user enable caldo-monitor.service >/dev/null
systemctl --user restart caldo-monitor.service
systemctl --user --no-pager --lines=0 status caldo-monitor.service
echo "To keep it running while logged out: loginctl enable-linger $(id -un)"
