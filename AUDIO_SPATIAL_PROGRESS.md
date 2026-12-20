# DUO Spatial Audio Arrangement & Host Mic Calibration — Progress Tracker

- **Branch:** `feature/duo-spatial-audio` (isolated from `main`; `main` untouched)
- **Last Updated:** 2026-12-20

## Architecture Decision (Step 1)
- **Gain/Delay Authority:** **Host** (`SyncMusicEngine` on Windows, `SampleAccurateAudioEngine` on Android when acting as Host).
  - Because `hubServer.ts` broadcasts a single shared `DUOS` (`0x44554f53`) PCM stream over `/ws/audio` to all `audioSyncEnabled` peers, the Host computes per-speaker `{ finalGainDb, linearGain, totalDelayMs, acousticDelayMs, micDelayOffsetMs }`, applies its own local parameters directly, and pushes **versioned backward-compatible** control messages to each Client.
- **Protocol Messages (versioned, safely ignored by older Clients):**
  - `spatial_audio_params` (`version: 1`)
  - `spatial_calibration_sweep` (`version: 1`)
  - `spatial_calibration_ack` (`version: 1`)
- **Unified Storage Schema (`schemaVersion: 1`):**
  - Windows: `%APPDATA%\duo-windows\spatial-audio-config.json` (IPC `duo:getSpatialAudioConfig` / `duo:saveSpatialAudioConfig`)
  - Android: `SharedPreferences` key `duo_spatial_audio_config_v1` (`SpatialAudioStore`)
  - Fields: `mode` (`'auto' | 'manual'`), `attenuationK` (default `0.7`, range `0.5–1.0`), `masterGainDb`, `gridCellMeters` (`0.5`), `stabilitySpreadThresholdMs` (`5`), `selectedMicDeviceId`, and `speakers[deviceId]` (`xMeters`, `yMeters`, `manualTrimDb`, `micGainOffsetDb`, `micDelayOffsetMs`, `lastCalibration`).
  - Defaults: Host at `(0.0, 1.0)` m; Clients placed around `(0, 0)` on a balanced ring (`(-1.2, 1.2)`, `(1.2, 1.2)`, `(-1.2, -1.2)`, `(1.2, -1.2)`, ... snapped to `0.1 m`).

## Step Status

| Step | Scope | Status | Verification / Notes |
|---|---|---|---|
| **Step 1** | Survey, Host/Client decision, unified schema, persistence & versioned protocol | **PASS** | Commit `f5a229e` |
| **Step 2** | 2D Spatial Speaker Arrangement UI & `0.1 m` Engine (Windows + Android) | **PASS** | Pure TS+Kotlin engines, dotted grid UI, gain ramp 35ms, delay debounce 220ms, structured logs; Windows `npm run build` PASS, Android `compileDebugKotlin` PASS |
| **Step 3** | Host Mic Auto-Calibration & Verification (Windows + Android) | **PASS** | Single-session raw capture (AEC/NS/AGC off, zero monitoring), FFT first-arrival peak, outlier/median filter, `±6 dB` clamp, `30 ms` safety cutoff |
| **Step 4a** | Unit tests (shared 8-case matrix: TS + Kotlin) | **PASS** | TS `node --experimental-strip-types --test`: **8/8 PASS** (`0 fail`, `213 ms`); Android JUnit `testDebugUnitTest`: **8/8 PASS** (`BUILD SUCCESSFUL`) |
| **Step 4b** | Clean builds (`DUO.exe` + `app-debug.apk`) | **PASS** | Windows `release-spatial-audio/win-unpacked/DUO.exe` PASS; Android `app-debug.apk` PASS |
| **Step 4c** | Real-device APK deploy & `RECORD_AUDIO` grant | **PASS** | Installed `app-debug.apk` on `HTC 5G Hub` `192.168.1.33:5555` and `192.168.1.32:5555` via SDK `adb 37.0.3`; `RECORD_AUDIO: granted=true`; `MainActivity` + `:19843` launched cleanly |
| **Step 4d** | Live Host↔Client acoustic sweep + mic verification | **BLOCKED (phần cứng/phiên chạy)** | Running Windows `DUO.exe` is older `release-close-prompt` (must switch to `release-spatial-audio/win-unpacked/DUO.exe`), and physical mic placement at listener position with unmuted speakers requires user presence |
