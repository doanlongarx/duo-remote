# DUO Spatial Audio Arrangement & Host Mic Calibration — Progress Tracker

- **Branch:** `feature/duo-spatial-audio` (isolated from `main`)
- **Last Updated:** 2026-12-20

## Architecture Decision (Step 1)
- **Gain/Delay Authority:** **Host** (`SyncMusicEngine` on Windows, `SampleAccurateAudioEngine` on Android when acting as Host).
  - Because `hubServer.ts` broadcasts a single shared `DUOS` (`0x44554f53`) PCM stream over `/ws/audio` to all `audioSyncEnabled` peers, the Host computes per-speaker `{ finalGainDb, linearGain, totalDelayMs, acousticDelayMs, micDelayOffsetMs }`, applies its own local parameters directly, and pushes **versioned backward-compatible** control messages to each Client.
- **Protocol Messages (versioned, ignored safely by older Clients):**
  - `spatial_audio_params` (`version: 1`)
  - `spatial_calibration_sweep` (`version: 1`)
  - `spatial_calibration_ack` (`version: 1`)
- **Unified Storage Schema (`schemaVersion: 1`):**
  - Windows: `%APPDATA%\duo-windows\spatial-audio-config.json` (IPC `duo:getSpatialAudioConfig` / `duo:saveSpatialAudioConfig`)
  - Android: `SharedPreferences` key `duo_spatial_audio_config_v1` (`SpatialAudioStore`)
  - Fields: `mode` (`'auto' | 'manual'`), `attenuationK` (default `0.7`, range `0.5–1.0`), `masterGainDb`, `gridCellMeters` (`0.5`), `stabilitySpreadThresholdMs` (`5`), `selectedMicDeviceId`, and `speakers[deviceId]` (`xMeters`, `yMeters`, `manualTrimDb`, `micGainOffsetDb`, `micDelayOffsetMs`, `lastCalibration`).
  - Defaults: Host placed at `(0.0, 1.0)` m; Clients placed around `(0, 0)` on a balanced ring (`(-1.2, 1.2)`, `(1.2, 1.2)`, `(-1.2, -1.2)`, `(1.2, -1.2)`, ... snapped to `0.1 m`).

## Step Status

| Step | Scope | Status | Commit / Notes |
|---|---|---|---|
| **Step 1** | Survey, Host/Client decision, unified schema, persistence & versioned protocol | **PASS** | `step1: spatial audio schema, protocol & architecture` |
| **Step 2** | 2D Spatial Speaker Arrangement UI & `0.1 m` Engine (Windows + Android) | **PENDING** | — |
| **Step 3** | Host Mic Auto-Calibration & Verification (Windows + Android) | **PENDING** | — |
| **Step 4** | Unit tests (TS + Kotlin), clean builds & real-device E2E verification | **PENDING** | — |
