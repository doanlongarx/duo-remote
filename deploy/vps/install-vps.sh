#!/usr/bin/env bash
set -euo pipefail

# DUO True Bonding VPS Relay — Ubuntu/Debian systemd installer
# Usage: sudo ./install-vps.sh [/path/to/duo-vps-relay]

if [[ "${EUID}" -ne 0 ]]; then
  echo "Error: run this script as root (sudo ./install-vps.sh)" >&2
  exit 1
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BIN_SRC="${1:-${SCRIPT_DIR}/duo-vps-relay}"
BIN_DST="/usr/local/bin/duo-vps-relay"
CFG_DIR="/etc/duo-vps-relay"
CFG_FILE="${CFG_DIR}/config.json"
SVC_FILE="/etc/systemd/system/duo-vps-relay.service"

if [[ ! -f "${BIN_SRC}" ]]; then
  echo "Error: duo-vps-relay binary not found at ${BIN_SRC}" >&2
  echo "Copy core-bonding/dist/linux/duo-vps-relay next to install-vps.sh or pass its path as argument 1." >&2
  exit 1
fi

echo "[1/5] Installing binary to ${BIN_DST}..."
install -m 0755 "${BIN_SRC}" "${BIN_DST}"

echo "[2/5] Preparing ${CFG_FILE}..."
mkdir -p "${CFG_DIR}"
chmod 0700 "${CFG_DIR}"

if [[ ! -f "${CFG_FILE}" ]]; then
  PSK="$("${BIN_DST}" --gen-key)"
  cat > "${CFG_FILE}" <<EOF
{
  "listenAddr": "0.0.0.0:19850",
  "pskHex": "${PSK}",
  "tunCidr": "10.251.0.1/24",
  "mtu": 1340,
  "maxClients": 8,
  "fecEnabled": false,
  "reorderMinMs": 10,
  "reorderMaxMs": 30
}
EOF
  chmod 0600 "${CFG_FILE}"
  echo "Generated new 256-bit PSK in ${CFG_FILE}."
else
  echo "Keeping existing ${CFG_FILE}."
fi

"${BIN_DST}" --config "${CFG_FILE}"

echo "[3/5] Opening UDP port 19850 if UFW is active..."
if command -v ufw >/dev/null 2>&1 && ufw status | grep -q "Status: active"; then
  ufw allow 19850/udp comment "DUO True Bonding VPS Relay"
fi

echo "[4/5] Installing systemd unit ${SVC_FILE}..."
install -m 0644 "${SCRIPT_DIR}/duo-vps-relay.service" "${SVC_FILE}"
systemctl daemon-reload
systemctl enable --now duo-vps-relay.service

echo "[5/5] Service status:"
systemctl --no-pager --full status duo-vps-relay.service || true

PUB_IP="$(curl -4 -fsS --max-time 3 https://api.ipify.org 2>/dev/null || hostname -I | awk '{print $1}')"
PSK_CUR="$(grep -oE '"pskHex"\s*:\s*"[0-9a-fA-F]+"' "${CFG_FILE}" | head -n1 | cut -d'"' -f4)"
echo ""
echo "============================================================"
echo "DUO True Bonding VPS Relay READY"
echo "  VPS Endpoint : ${PUB_IP}:19850"
echo "  PSK (256-bit): ${PSK_CUR}"
echo "  Quick URI    : duo-vps://${PUB_IP}:19850?psk=${PSK_CUR}"
echo "============================================================"
