# DUO — Ultra-Low-Latency Bidirectional Protocol (v1)

DUO connects a **Windows Desktop** and an **Android Device** over LAN Wi-Fi or USB Cable (`adb reverse` / `adb forward`) using dedicated low-latency channels with `TCP_NODELAY` and zero compression buffering.

## 1. Network Architecture & Ports

| Service | Port | Protocol | Purpose |
| :--- | :--- | :--- | :--- |
| Windows Core Hub | `19840` | HTTP + WebSocket | Single-port control, video, audio WS + HTTP file/music streaming |
| Android Media Server | `19841` | HTTP | Range-enabled streaming for Android local music library & file pulls |
| LAN Discovery Beacon | `19842` | UDP Broadcast | Zero-config automatic peer discovery on LAN |

### WebSocket Endpoints (on Windows Hub `:19840`)
- `/ws/control` — JSON control plane, remote input events, RTT telemetry, file notifications, music sync.
- `/ws/video` — Raw binary H.264 Annex-B frames (dedicated socket, drop-on-congestion, `perMessageDeflate: false`).
- `/ws/audio` — Raw binary 48kHz 16-bit stereo PCM chunks (10ms = 1920 bytes, 0ms codec latency).

### HTTP Endpoints (on Windows Hub `:19840`)
- `GET /api/info` — Device metadata, display size, paired status.
- `POST /api/files/upload` — Direct binary stream upload (Android → Windows).
- `GET /api/files/download/:id` — Direct binary download with `Accept-Ranges` (Windows → Android).
- `GET /api/music/list` — Windows local music library index.
- `GET /api/music/stream/:id` — HTTP `206 Partial Content` range audio stream.

### USB 0ms Mode (ADB Bridge)
When Android is connected via USB, Windows automatically executes:
```
adb reverse tcp:19840 tcp:19840
adb forward tcp:19841 tcp:19841
```
Android then connects directly to `127.0.0.1:19840` over USB 3.0 (~10–15ms glass-to-glass latency, 40+ Mbps video, 100+ MB/s file transfers).

---

## 2. Binary Frame Formats

### Video Frame (`/ws/video`) — 20-byte Big-Endian Header
| Offset | Size | Type | Description |
| :--- | :--- | :--- | :--- |
| 0 | 4 | ASCII | Magic `"DUOV"` (`0x44554F56`) |
| 4 | 1 | uint8 | Flags: `0x01` Keyframe, `0x02` Config (SPS/PPS), `0x04` Win→And (0 = And→Win) |
| 5 | 1 | uint8 | Codec: `1` = H.264 Annex-B (`00 00 00 01`) |
| 6 | 2 | uint16 | Encoded width (px) |
| 8 | 2 | uint16 | Encoded height (px) |
| 10 | 2 | uint16 | Frame sequence number |
| 12 | 8 | int64 | Capture timestamp (µs) |
| 20 | N | bytes | Raw Annex-B NAL unit payload |

### Audio Frame (`/ws/audio`) — 16-byte Big-Endian Header
| Offset | Size | Type | Description |
| :--- | :--- | :--- | :--- |
| 0 | 4 | ASCII | Magic `"DUOA"` (`0x44554F41`) |
| 4 | 1 | uint8 | Flags: `0x01` Win→And, `0x00` And→Win |
| 5 | 1 | uint8 | Channels (`2` = stereo) |
| 6 | 2 | uint16 | Sample rate (`48000` Hz) |
| 8 | 8 | int64 | Timestamp (µs) |
| 16 | N | bytes | Signed 16-bit Little-Endian interleaved PCM (`1920` bytes per 10ms) |

---

## 3. Control Messages (`/ws/control`)

JSON payloads with a `type` discriminator:
- `hello`, `ping`, `pong`
- `stream_start`, `stream_config`, `stream_stop`, `request_keyframe`, `stream_status`
- `mouse_move`, `mouse_button`, `mouse_scroll`, `touch`, `key`, `text`, `android_action`, `win_shortcut`
- `file_offer`, `file_progress`
- `audio_bridge_start`, `audio_bridge_stop`
- `music_library_sync`, `music_control`, `music_state`
