#!/bin/bash
# Install / update the Synchrofazotron control panel as a systemd service.
#
# Two modes:
#   1) locally (files next to the script):   sudo bash install.sh
#   2) straight from GitHub (install OR update):
#        curl -fsSL https://raw.githubusercontent.com/kwiato/synchrofazotron/main/web/install.sh | sudo bash
set -euo pipefail

REPO="${PISTREAM_REPO:-kwiato/synchrofazotron}"
BRANCH="${PISTREAM_BRANCH:-main}"
RAW="https://raw.githubusercontent.com/$REPO/$BRANCH/web"
FILES=(pistream_panel.py pistream-panel.service bt-agent.service
       improv_wifi.py pistream-improv.service
       ui/style.css
       app/dist/index.html app/dist/assets/index.js app/dist/assets/index.css)
DEST=/opt/pistream-panel

# Local mode ONLY when the script was run as a file (bash install.sh).
# With `curl | bash` $0 is "bash" — then we always download from GitHub, even
# if (stale) panel files happen to be lying around in the current directory.
SRC_DIR="$(cd "$(dirname "$0")" 2>/dev/null && pwd || echo .)"
if [[ "$(basename -- "$0")" != "install.sh" || ! -f "$SRC_DIR/pistream_panel.py" \
      || ! -f "$SRC_DIR/ui/style.css" ]]; then
  echo "==> Downloading $REPO@$BRANCH from GitHub"
  SRC_DIR="$(mktemp -d)"
  trap 'rm -rf "$SRC_DIR"' EXIT
  for f in "${FILES[@]}"; do
    mkdir -p "$SRC_DIR/$(dirname "$f")"
    curl -fsSL --retry 5 --retry-delay 2 "$RAW/$f" -o "$SRC_DIR/$f"
  done
fi

echo "==> Installing bt-agent (headless auto-accept for BT pairing)"
if ! command -v bt-agent >/dev/null 2>&1; then
  DEBIAN_FRONTEND=noninteractive apt-get install -y bluez-tools
fi
install -m 0644 "$SRC_DIR/bt-agent.service" /etc/systemd/system/bt-agent.service

echo "==> Bluetooth device class: Audio/Loudspeaker (0x240414)"
# Source UIs (projectors, TVs, phones) filter by the Class of Device: with the
# default "computer" class they skip us as an audio output — tapping the entry
# does nothing while a JBL right next to it connects fine. 0x240414 = service
# Audio+Rendering, major A/V, minor Loudspeaker — i.e. a proper BT speaker.
# Devices paired BEFORE the change cache the old class: unpair + pair again.
#
# JustWorksRepairing = always: a device that "forgot" the Pi and pairs again
# is accepted. BlueZ's default (never) rejects it while the Pi still holds the
# old key, so re-pairing fails until the entry is removed on the Pi too.
# FastConnectable = true: the adapter listens for connections more often, so
# paired devices connect faster and more reliably (costs a little power).
BT_MAIN=/etc/bluetooth/main.conf
BT_CHANGED=0
# set_bt_general KEY VALUE — set KEY in the [General] section of main.conf
set_bt_general() {
  local key=$1 val=$2
  [[ $(grep -cE "^$key *=" "$BT_MAIN") == 1 ]] \
    && grep -qE "^$key *= *$val *\$" "$BT_MAIN" && return 0
  # drop every active line for the key (a later duplicate would win in BlueZ),
  # then write it once: over the stock commented line, or right after [General]
  sed -i -E "/^$key *=/d" "$BT_MAIN"
  if grep -qE "^# *$key *=" "$BT_MAIN"; then
    sed -i -E "0,/^# *$key *=.*/s||$key = $val|" "$BT_MAIN"
  else
    sed -i -E "0,/^\[General\]/s||[General]\n$key = $val|" "$BT_MAIN"
  fi
  BT_CHANGED=1
}
if [[ ! -f $BT_MAIN ]] || ! grep -q '^\[General\]' "$BT_MAIN"; then
  # leading newline: the file may not end with one
  printf '\n[General]\n' >> "$BT_MAIN"
fi
set_bt_general Class 0x240414
set_bt_general JustWorksRepairing always
set_bt_general FastConnectable true
if [[ $BT_CHANGED == 1 ]]; then
  # bt-agent (Requires=bluetooth) stops with this restart — it is restarted
  # further down once the services are all in place.
  systemctl restart bluetooth 2>/dev/null || true
fi

echo "==> Copying the panel to $DEST"
install -d "$DEST" "$DEST/ui" "$DEST/app/dist/assets"
install -m 0755 "$SRC_DIR/pistream_panel.py" "$DEST/pistream_panel.py"
install -m 0755 "$SRC_DIR/improv_wifi.py" "$DEST/improv_wifi.py"
install -m 0644 "$SRC_DIR/ui/style.css" "$DEST/ui/"

# Improv Wi-Fi BLE provisioning needs D-Bus + GLib bindings (a GATT server
# can't be done with the panel's stdlib-only approach). hcitool (bluez legacy
# tools) is used for the advertising the Pi controller's extended-advertising
# firmware rejects — see improv_wifi.py.
if ! python3 -c "import dbus, gi" >/dev/null 2>&1 || ! command -v hcitool >/dev/null 2>&1; then
  DEBIAN_FRONTEND=noninteractive apt-get install -y python3-dbus python3-gi bluez
fi

# Prebuilt Preact panel (web/app) served at /app — shipped as static files
# (the Pi has no Node). Stable filenames, so this fixed list stays valid.
install -m 0644 "$SRC_DIR/app/dist/index.html" "$DEST/app/dist/index.html"
install -m 0644 "$SRC_DIR/app/dist/assets/index.js" \
                "$SRC_DIR/app/dist/assets/index.css" "$DEST/app/dist/assets/"

echo "==> Installing systemd services"
install -m 0644 "$SRC_DIR/pistream-panel.service" /etc/systemd/system/pistream-panel.service
install -m 0644 "$SRC_DIR/pistream-improv.service" /etc/systemd/system/pistream-improv.service
systemctl daemon-reload
systemctl enable bt-agent.service pistream-panel.service pistream-improv.service
# restart (not enable --now): on update this swaps the running process for the new code
systemctl restart pistream-panel.service
# bt-agent needs bluetooth.service; on a fresh system bluez may not be usable
# until after a reboot — it is enabled above, so it will start on its own then
if systemctl cat bluetooth.service >/dev/null 2>&1; then
  systemctl restart bt-agent.service
  systemctl restart pistream-improv.service || true
else
  echo "    bluetooth.service not present yet — bt-agent + improv will start after reboot"
fi

echo "==> Advertising the panel over mDNS (_pistream._tcp) via avahi"
if ! command -v avahi-daemon >/dev/null 2>&1; then
  DEBIAN_FRONTEND=noninteractive apt-get install -y avahi-daemon
fi
MDNS_PORT="$(grep -oP 'PISTREAM_PANEL_PORT=\K[0-9]+' /etc/systemd/system/pistream-panel.service || echo 8787)"
install -d /etc/avahi/services
cat > /etc/avahi/services/pistream.service <<EOF
<?xml version="1.0" standalone='no'?>
<!DOCTYPE service-group SYSTEM "avahi-service.dtd">
<service-group>
  <name replace-wildcards="yes">%h</name>
  <service>
    <type>_pistream._tcp</type>
    <port>${MDNS_PORT}</port>
  </service>
</service-group>
EOF
systemctl enable avahi-daemon >/dev/null 2>&1 || true
systemctl restart avahi-daemon || true

sleep 1
systemctl --no-pager --full status pistream-panel.service | head -n 8 || true

IP="$(tailscale ip -4 2>/dev/null | head -n1 || true)"
PORT="$(grep -oP 'PISTREAM_PANEL_PORT=\K[0-9]+' /etc/systemd/system/pistream-panel.service || echo 8787)"
echo
echo "==> Done. Panel available at:"
[ -n "$IP" ] && echo "    http://$IP:$PORT        (Tailscale)"
echo "    http://$(hostname):$PORT   (MagicDNS / LAN)"
