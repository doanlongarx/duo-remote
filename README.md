# DUO v2.0 — Ultra-Low-Latency Multi-Display, Hi-Res DSD/FLAC Sync & Network Bonding Remote Suite

Ứng dụng điều khiển từ xa, mở rộng nhiều màn hình, truyền file tốc độ tối đa, stream nhạc Hi-Res đồng bộ đa thiết bị và cộng gộp băng thông mạng giữa **Windows** và nhiều thiết bị **Android** cùng lúc — giao diện tối giản Swiss Editorial.

---

## Tính năng đầy đủ (v2.0.0)

1. **Điều khiển hai chiều siêu thấp độ trễ (4–9ms LAN · ~10ms USB 0ms) & Xoay màn hình từ xa**
   - Hỗ trợ đầy đủ **Cảm ứng** (Trackpad + Direct Touch), **Chuột USB/Bluetooth rời** (Hover, Trái/Phải/Giữa, Con lăn dọc/ngang), và **D-Pad / Remote TV** (D-Pad Cursor & D-Pad Keys).
   - Hỗ trợ **mọi độ phân giải dọc & ngang**, luôn giữ đúng tỉ lệ gốc (`Auto`, `720p`, `1080p`, `1440p`, `4K`, `Portrait 720×1280 / 1080×1920`, `Native`, `Custom W × H` kèm đảo chiều `⇄`).
   - **Xoay màn hình thiết bị đang bị điều khiển 90°/180°/270°/0°** theo cả hai chiều (Windows xoay Android qua Control + ADB; Android xoay màn hình Windows qua Win32 `ChangeDisplaySettingsW`).

2. **Mở rộng màn hình (Monitor #2, Monitor #3, ..., Monitor #N) & Kết nối trực tiếp không cần Wi-Fi/Router**
   - Kết nối đồng thời nhiều thiết bị Android làm **Monitor #2, Monitor #3, ..., Monitor #N** (chế độ Mirror hoặc Extended Workspace độc lập).
   - Hỗ trợ **Wi-Fi Direct (Direct P2P)** tạo nhóm kết nối trực tiếp giữa các thiết bị (`192.168.49.1`) mà không cần router/Wi-Fi trung gian, cộng thêm **USB 0ms (ADB Bridge)** và **LAN Wi-Fi**.

3. **Stream nhạc Hi-Res mọi độ phân giải (DSD64/128/256/512 · FLAC · WAV 24-bit/192kHz–384kHz) đồng bộ đa thiết bị & Pre-Cache**
   - Tích hợp lõi giải mã DSD (`DsdHeaderParser`, bộ lọc decimation 64-bit 3rd-order CIC) và `StreamCacheManager` (LRU disk cache 1 GB) kế thừa từ dự án **Hires-DAC**.
   - **Pre-Cache chủ động trên thiết bị nhận**: Thiết bị nhận tự động tải trước (pre-cache) toàn bộ bài nhạc Hi-Res/DSD/FLAC vào bộ nhớ đệm cục bộ trước khi phát để load và phát **mượt mà tuyệt đối không giật lag**.
   - **Đồng bộ toàn thời gian tới nhiều thiết bị cùng lúc**: Đồng bộ đồng hồ NTP-style (`clock_sync_req/res`, độ lệch ±2–5ms), phát đồng thời tại cùng thời điểm `startAtServerMs` và liên tục hiệu chỉnh trôi (`music_sync_beacon` mỗi 2 giây).
   - **Live System Audio Bridge (48kHz PCM lossless)**: Phát âm thanh hệ thống Windows đồng thời ra tất cả thiết bị Android.

4. **Chia sẻ & Cộng gộp mạng đa phần cứng (Network Bonding Mesh)**
   - Trên mọi chế độ kết nối cục bộ/trực tiếp (LAN, USB, Wi-Fi Direct — tự động tắt khi dùng Remote xác thực qua mạng Online), toàn bộ thiết bị kết nối chia sẻ và cộng gộp băng thông phần cứng (Wi-Fi + 5G/LTE + Ethernet) thông qua **DUO Bonded Mesh Proxy (`:19845` trên Windows ↔ `:19843` trên từng Android Helper)**.
   - Thiết bị làm việc chính (**Primary**) nhận sự hỗ trợ băng thông tối đa từ các thiết bị phụ (**Monitor #2, #3, ..., #N**), đồng thời thiết bị mạng mạnh chia sẻ internet cho thiết bị yếu hơn.

5. **Xác thực lần đầu đa kênh & Remote toàn cầu (Global WAN)**
   - Xác thực 1 lần duy nhất qua **Email (SMTP)**, **Phone (SMS)**, **Telegram Bot**, hoặc **Zalo OA/ZNS** (phiên ký HMAC-SHA256).
   - Remote ở bất cứ đâu trên thế giới qua **9-digit Global Device ID** thông qua `cloud-relay/` (kèm `Dockerfile` và `render.yaml` deploy 1 chạm).

6. **Tự động cập nhật Online trong ứng dụng (GitHub Releases Auto-Updater)**
   - Cả ứng dụng Windows và Android tự động kiểm tra bản phát hành mới nhất trên GitHub (`doanlongarx/duo-remote`), tải xuống ngay trong app và cài đặt APK / bản cập nhật trực tiếp.

---

## Khởi chạy & Cài đặt
- **Windows**: Chạy `Start-DUO-Windows.bat` (cổng Hub `19840`, Bonded Mesh Proxy `19845`).
- **Cloud Relay (Remote toàn cầu)**: Chạy `Start-DUO-CloudRelay.bat` (cổng `19850`) hoặc deploy thư mục `cloud-relay/` lên Render/VPS.
- **Android**: Tải và cài `DUO-v2.0.0.apk` từ trang [GitHub Releases](https://github.com/doanlongarx/duo-remote/releases).
