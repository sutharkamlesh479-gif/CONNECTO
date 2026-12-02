# CONNECTO FINAL — Project Audit & Bug List

**Backup created before edits:** `backups/final-pre-20261130-091800/`

---

## Verified Root Causes & Bug Inventory

### P0 — Critical Stability, Crashes & Broken Contracts

1. **BUG-01 (`KeyError: 'root' / 'label'` in Windows GUI Drive Detection)**
   - **Location:** `windows/connecto_fs.py` (`detect_available_drives`), `windows/connecto_gui.py` (`populate_drives`).
   - **Root Cause:** `detect_available_drives()` returns `drive_id`, `letter`, `name`, `mount`, etc. without emitting `"root"` and `"label"`, while `connecto_gui.py` directly indexes `d["root"]` and `d["label"]`, causing an immediate `KeyError` crash.
   - **Fix:** Emit both canonical fields (`drive_id`, `letter`, `name`, `mount`, ...) AND compatibility aliases (`root`, `label`) in `connecto_fs.py`, and use `.get()` fallbacks in both `connecto_gui.py` and Android `DriveInfoDto`.

2. **BUG-02 (Android File Manager `LazyColumn` Duplicate Key Crash + Symlink/Reparse Resolution + Unbounded Directory Load)**
   - **Location:** `app/src/main/java/com/example/ui/screens/MultiDriveFileManagerSection.kt:526`, `FileTransferScreen.kt:254,732`, `windows/connecto_fs.py:373`.
   - **Root Cause:**
     - `connecto_fs.py` called `str(item.resolve())` on every listed child entry, following Windows junctions/reparse points/symlinks. Multiple junctions or links resolving to the same target path caused duplicate `path` values in `entries`.
     - Android `LazyColumn` used `items(entries, key = { it.path })`, causing a fatal Compose `IllegalArgumentException: Key "..." was already used`.
     - `list_directory_entries()` returned the entire directory unpaginated, risking multi-MB JSON spikes, main-thread sort stalls, and OOM in Android HTTP response buffering for large directories (10,000+ entries).
   - **Fix:**
     - Use `os.scandir(io_path)` with `follow_symlinks=False`, preserve logical `os.path.normpath` entry paths, record `is_symlink` metadata safely, catch per-entry `OSError`/`PermissionError`, support Windows long-path `\\?\` prefix for I/O, and implement server-side cursor/offset pagination (`offset`, `limit`, `total_count`, `has_more`, `skipped_count`).
     - Use unique composite keys (`"${index}:${entry.path}:${entry.name}"`) across all Compose `LazyColumn`s and add incremental "Load more" pagination in Android UI/ViewModel.

3. **BUG-03 (Concurrency Races, Conflict-Dialog Routing Bug & Network Reliability)**
   - **Location:** `app/src/main/java/com/example/ui/viewmodel/ConnectoViewModel.kt`, `ConnectoNetworkClient.kt`.
   - **Root Cause:**
     - Rapid folder switches/searches/refreshes launch parallel coroutines without cancelling superseded `browseJob` / `searchJob` / `drivesJob`, allowing stale network responses to overwrite newer directory views.
     - `FileConflictPromptState` guessed FS vs Workspace mode using `targetDir.contains(':') || targetDir.contains('\\')`.
     - `downloadFileFromPc` / chunked uploads lacked explicit transient-drop retry handling and clean multi-drive conflict routing.
   - **Fix:** Add structured job cancellation (`fsBrowseJob`, `fsSearchJob`, `fsDrivesJob`, `activityJob`), explicit `isMultiDriveFs` flag on `FileConflictPromptState`, bounded drive metadata cache, and chunked upload retry on transient I/O errors.

4. **BUG-04 (Unready/Disconnected Drive Probes & Re-enumeration Overhead in `connecto_fs.py`)**
   - **Location:** `windows/connecto_fs.py`.
   - **Root Cause:** Every single file API request called `detect_available_drives()`, probing potentially slow/disconnected network or optical drives synchronously and blocking FastAPI worker threads. Windows long paths (>260 chars) and reserved names (`CON`, `PRN`, `NUL`, etc.) lacked dedicated validation.
   - **Fix:** Add thread-safe TTL drive caching (`force_refresh=True` only on explicit drive refresh), guarded `stat`/`disk_usage` error handling, long-path `\\?\` I/O wrapper on Windows, and strict reserved/invalid filename checks.

5. **BUG-05 (Windows GUI Thread Blocking & Unconditional Server Stop on Window Close)**
   - **Location:** `windows/connecto_gui.py`.
   - **Root Cause:** Drive population, saving drive settings, starting/stopping uvicorn, and opening dialogs blocked the Tkinter main thread. Closing the GUI always stopped the server even if the user wants background/startup operation.
   - **Fix:** Offload drive probes and server start/stop to worker threads with `event_queue` updates, add Startup Manager policy (`stop_server_on_exit`), and add Phone Screen Viewer, VIP Wake management, and Safe Diagnostics actions.

---

### P0/P1 — Security, Architecture & Feature Gaps Targeted in Phases 2–6

6. **GAP-01 (VIP Device Keypair Identity & Separate Minimal VIP Wake Agent)**
   - `paired_devices.json` lacked asymmetric public keys/fingerprints, `vip_wake_allowed` authorization, wake audit logs, and an independent `connecto_wake_agent.py` process.

7. **GAP-02 (Startup Manager & Single-Instance Protection)**
   - No `config/startup.json`, Windows Task Scheduler integration, or cross-process mutex/lock preventing duplicate server/GUI/wake launches.

8. **GAP-03 (Relay Security, Wake Routing, WebRTC/ICE Signaling & Transport Telemetry)**
   - `connecto.py` passed `relay_secret` in WebSocket query parameters; relay lacked `wake_agent` role, WebRTC signaling (`rtc_offer`/`rtc_answer`/`rtc_ice`), STUN/TURN configuration, and RTT/packet-loss telemetry.

9. **GAP-04 (Two-Way Screen Mirroring & Adaptive Congestion Control)**
   - Windows → Android lacked adaptive FPS/resolution/bitrate congestion throttling and pause state sync; Android → Windows (`MediaProjection` foreground service + Windows viewer) was absent.

10. **GAP-05 (PC Activity Monitor & Privacy-Safe Chrome Extension)**
    - Only flat process listing existed; visible open window enumeration (active/minimized/titles) and dedicated MV3 Chrome Extension + local/native bridge gated by `chrome_tabs_enabled` were absent.

11. **GAP-06 (Auth Verification Timing Benchmark, Fast Session Refresh & 10 Granular Scopes)**
    - No timing breakdown telemetry (`ui_ms`, `network_ms`, `kdf_ms`, `server_verify_ms`, `config_ms`), no fast refresh-token rotation for existing sessions, and missing granular scopes (`pc_status`, `activity_monitor`, `chrome_tabs`, `vip_wake`).
