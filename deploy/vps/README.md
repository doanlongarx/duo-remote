# Triển khai `duo-vps-relay` (DUO True Bonding — Giai đoạn 2)

## Cách 1 (Khuyên dùng): `systemd` binary trực tiếp trên Ubuntu 22.04/24.04 hoặc Debian 12

1. Chép file `core-bonding/dist/linux/duo-vps-relay` và thư mục `deploy/vps/` lên VPS:
   ```bash
   scp core-bonding/dist/linux/duo-vps-relay deploy/vps/install-vps.sh deploy/vps/duo-vps-relay.service root@<VPS_IP>:/tmp/duo-vps/
   ```
2. Chạy script cài đặt tự động (tự sinh PSK 256-bit, mở UFW `19850/udp`, cài & chạy `systemd`):
   ```bash
   ssh root@<VPS_IP> "cd /tmp/duo-vps && chmod +x install-vps.sh && ./install-vps.sh"
   ```
3. Sao chép dòng `VPS Endpoint` & `PSK` (hoặc `duo-vps://...`) dán vào mục **True Bonding qua VPS (Giai đoạn 2)** trong ứng dụng DUO Windows/Android.
4. Dừng / gỡ sạch (tự động xóa sạch toàn bộ rule `iptables` & interface `duo-vps0`):
   ```bash
   sudo systemctl stop duo-vps-relay
   ```

## Cách 2 (Dự phòng): Docker Compose

1. Tạo `config.json` (dùng `duo-vps-relay --gen-key` để lấy `pskHex`) đặt cạnh `duo-vps-relay` và `docker-compose.yml`.
2. Khởi chạy:
   ```bash
   docker compose up -d
   ```
