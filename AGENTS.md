---
description: Tự động đẩy mã nguồn và bản dựng mới của DUO lên GitHub (doanlongarx/duo-remote) mỗi lần có bản mới.
---

# DUO — Quy tắc tự động sửa lỗi & đẩy lên GitHub khi có bản mới

## 0. Tự động sửa lỗi phát hiện được (không cần hỏi lại)
- Khi kiểm tra log, chạy test, hoặc kiểm thử thực địa phát hiện lỗi rõ ràng (bug logic, crash, lệch đồng bộ, lỗi UI/tương phản), **chủ động vá ngay**, chạy lại unit test + build để xác nhận, cài đặt lên thiết bị nếu đang kết nối ADB, rồi báo cáo ngắn gọn kết quả đã sửa.

## 0.5. KHÓA MÃ NGUỒN — Android điều khiển Windows trong mạng nội bộ (LAN) [TUYỆT ĐỐI KHÔNG ĐỘNG TỚI]
- Tính năng **DUO dùng Android điều khiển thiết bị Windows trong mạng nội bộ (LAN)** đã ổn định và chạy rất tốt.
- **NGHIÊM CẤM** tự ý chỉnh sửa, refactor hoặc thay đổi bất kỳ luồng điều khiển Android → Windows qua LAN nào (bao gồm xử lý chạm/chuột/trackpad/bàn phím/giải mã video cho `remoteOs == "windows"` trong `DisplayScreen.kt`, `WindowsTrackpadMapper.kt`, `DuoClient.kt` (`sendMouse*`, `sendKeyToWindows`, `sendTextToWindows`, `sendWinShortcut`, `startControlWindows`), `win32Input.ts`, và nhánh tiêm chuột/phím từ Android sang Windows trong `hubServer.ts`), **TRỪ KHI người dùng yêu cầu trực tiếp nhắc đích danh tính năng này**.

## 0.8. KIỂM TRA XUNG ĐỘT LIÊN ỨNG DỤNG TRƯỚC KHI BUILD (BẮT BUỘC CHO MỌI APP MỚI & BẢN CẬP NHẬT)
- Hệ sinh thái ứng dụng của người dùng chạy đồng thời trên cùng thiết bị gồm: **DUO (`com.duo.remote`)**, **Hires-DAC (`com.hifihub.tv`)**, **Sound-DAC (`com.sounddac.player`)**, **Wi-Fi Hi-Res Audio (`com.wifihires.audio`)**, **USB DAC Bridge (`com.mibox.usbdacbridge`)**, và các ứng dụng nghe nhạc hệ thống (YouTube, Spotify, Apple Music, TikTok, Zalo...).
- **TRƯỚC KHI BUILD** bất kỳ ứng dụng mới hoặc tính năng mới nào có đụng tới một trong các tài nguyên dùng chung sau, Antigravity **PHẢI rà soát xung đột, báo ngay cho người dùng và đề xuất hướng xử lý trước khi build**:
  1. **USB Host / USB DAC (`UsbManager`, `claimInterface`, AOA, `snd-usb-audio`)**:
     - App KHÔNG phải trình phát USB DAC (như DUO) **TUYỆT ĐỐI KHÔNG** mở/xin quyền/probe thiết bị USB có bất kỳ interface `CLASS_AUDIO (0x01)` nào (kể cả DAC composite có thêm `0xFF`/`0x03` hoặc OEM VID).
     - App phát nhạc USB DAC trực tiếp **PHẢI** triển khai giao thức trọng tài thống nhất **`com.hires.audio.ACTION_USB_AUDIO_CLAIM` / `ACTION_USB_AUDIO_RELEASE`** (`owner_package`, `owner_mode` = `DIRECT_USB` | `SYSTEM_AUDIO`, `timestamp_ms`, `reason`), **KHÔNG giữ `claimInterface(..., true)` khi rảnh/tạm dừng**, và đăng ký cả `AudioFocus` lẫn `AudioManager.AudioPlaybackCallback` (API 26+) để **tự động nhả USB DAC về `audioserver` ngay lập tức (0 hỏi người dùng)** khi app khác được dùng sau cùng/đang phát trên màn hình chính.
  2. **`audioserver` / `AudioTrack` / `AudioFocus`**:
     - Mọi app phát âm thanh (bao gồm DUO) **PHẢI** đăng ký `AudioFocus` + nhận `ACTION_USB_AUDIO_CLAIM`, tự phát `ACTION_USB_AUDIO_CLAIM(SYSTEM_AUDIO)` khi bắt đầu phát, và **tự động `release()` `AudioTrack` sau khi dừng/rảnh (~1.5–2.5s)** — tuyệt đối không ghi silence vô hạn giữ `audioserver` bận.
  3. **Hiệu năng & chống treo lag**:
     - Cấm gọi `startForegroundService()` / `NotificationManager.notify()` lặp lại liên tục khi nội dung không đổi.
     - Cấm poll `IUsbManager` (`deviceList`/`accessoryList`) dày đặc (<10s) — phải chạy theo sự kiện attach/detach + poll nền chậm khi màn hình sáng.
     - Cấm chạy `Thread.sleep`, đọc/ghi file, hoặc Speedtest/HTTP nặng trên Main UI thread hoặc tự động định kỳ gây nghẽn băng thông.
  4. **Tài nguyên độc quyền khác**: Kiểm tra trùng cổng TCP/UDP cục bộ (`19840–19855`, `48500+`), xung đột `MediaProjection`, `AccessibilityService`, và `applicationId` trùng nhau trước khi build.

## 1. Commit sạch & tự động Push nhánh hiện tại lên `origin` (`doanlongarx/duo-remote`):
   - Kiểm tra `git status` — tuyệt đối không commit thư mục build artifact (`windows-app/release*/`, `*.exe`, `android-app/app/build/`, `core-bonding/dist/`).
   - Commit trên nhánh đang làm việc với thông điệp rõ ràng.
   - Đẩy ngay lên GitHub: `git push -u origin <current-branch>` (hook `.git/hooks/post-commit` cũng tự động thực hiện bước này sau mỗi lần `git commit`, trừ khi đặt `DUO_SKIP_AUTO_PUSH=1`).

2. **Tự động phát hành GitHub Release mỗi lần có bản dựng mới (`.apk` / `.exe`):**
   - Dùng script chuẩn của dự án:
     ```powershell
     powershell -ExecutionPolicy Bypass -File "d:\Remote Desktop - Android\scripts\publish-github-release.ps1" -Bump minor -Notes "Mô tả ngắn các thay đổi"
     ```
     (hoặc truyền `-Version "X.Y.Z"` / `-Bump patch` tùy mức thay đổi; dùng `-SkipBuild` nếu vừa build xong).
   - Script sẽ tự động:
     - Đồng bộ số phiên bản ở cả 4 nơi (`windows-app/package.json`, `windows-app/electron/updater.ts`, `android-app/app/build.gradle.kts`, `android-app/app/src/main/java/com/duo/remote/core/AppUpdater.kt`),
     - Build sạch Windows (`DUO-Setup-X.Y.Z.exe`, `DUO-Portable-X.Y.Z.exe`) và Android (`DUO-vX.Y.Z.apk`),
     - Commit, tạo tag `vX.Y.Z`, push nhánh + tag lên `origin`,
     - Tạo/cập nhật GitHub Release `vX.Y.Z` trên `doanlongarx/duo-remote` kèm đủ bộ cài `.apk` + `.exe` để trình cập nhật tự động trong app DUO nhận ngay bản mới.
   - Không tự ý sửa hoặc push trực tiếp lên `main` nếu đang làm việc trên nhánh tính năng mà người dùng chưa yêu cầu merge `main`.
