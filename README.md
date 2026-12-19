# Android ADB MCP Agent

Android 11+ (arm64-v8a / x86_64). Local Wireless Debugging ADB and embedded OpenAI Secure MCP Tunnel. No root, Termux or AccessibilityService.

## Setup
1. Enable developer options and Wireless Debugging. Enter its ADB connection port on the home screen, then press **Подключить по порту**. The last entered valid port is saved. If Android changes its port, enter the new one.
2. On first installation or if pairing was revoked, expand **Первичное сопряжение** and enter the separate pairing port and six-digit code. The ADB identity is kept in encrypted local settings. Notification pairing and mDNS discovery have been removed.
3. Enter the full tunnel ID and runtime API key with Tunnels Read + Use. The key can be remembered locally using Android Keystore encryption.
4. Press **Подключить MCP**. The foreground service has no fixed session timeout. Stop using the app or persistent notification.
5. Add the tunnel to ChatGPT Plugins and verify device_info.

Screenshots are allowed. Android's own protected windows remain protected. Process death stops the tunnel. Debug APK signatures may vary across CI runners; Android requires the same certificate for in-place updates.

[Secure MCP Tunnel](https://developers.openai.com/api/docs/guides/secure-mcp-tunnels) · [Material 3](https://developer.android.com/develop/ui/compose/designsystems/material3).

## ADB operations (0.2.3)
Enable Full ADB access once before starting the session. adb_shell runs device-side shell commands with stdout, stderr and exit code; adb_push and adb_pull transfer files; adb_install installs an APK from a device path or HTTPS URL with SHA-256; agent_info reports version and signing certificate. No root is granted. The agent does not require confirmation per command. ChatGPT and Android can still impose their own prompts. A self-update terminates the old process and MCP connection. Reopen the agent. Transfer and command deadlines remain bounded by the MCP tunnel.

## Fixed public test signing

This project uses a dedicated, reproducible public development certificate. `signing/generate-public-test-key.py` generates the same certificate and key on each build without secrets. CI pins certificate SHA-256 `c6ea5502216d2e23934455746a5483a0976679bfbc821a9169365bfb9e185f7d`. Anyone can reproduce the signing identity; it is test-only and must not be reused for other apps. The earlier randomly signed versions or any version signed with another certificate require one reinstall. Later versions signed with the same test certificate update in place if applicationId is unchanged and versionCode is increased. GitHub Actions publishes a directly installable APK and checksum; no repository Secrets are required.

## Fast UI engine (0.2.4)

The ADB session lazily starts a persistent `app_process` UiAutomation worker from the installed APK, communicating only through the existing shell-v2 stream. `ui_snapshot` returns compact visible UI nodes; `ui_batch` executes up to 40 local steps with selector-based click/find/wait, Unicode `set_text`, scrolling and multi-page `collect`, optional foreground-package guards and an explicit completion count. No AccessibilityService or separate network listener is installed. UI snapshots do not expose password/editable-field text. Opening chats can change unread state; collecting screens only sees UI content available through the platform. UI behavior depends on OEM and target app; the legacy `get_ui_tree` has a compressed-dump fallback, while batch calls report failure if the persistent worker is unavailable. `set_text` replaces text and some apps reject it. Refresh the ChatGPT MCP plugin to discover the two new tools. Fixed UI shell operations and screenshot binary capture now use shell-v2, not the legacy read-to-EOF stream. Benchmark on physical devices before making performance claims.

## Background reliability (0.2.5)

A user-started foreground session holds a partial CPU wake lock until STOP, retries a disconnected ADB transport only at the manually saved loopback port with the paired identity, and restarts a terminated tunnel runtime after transient failures with bounded exponential backoff. It never retries an uncertain UI action. If the runtime key was explicitly remembered, Android may recreate the sticky service after ordinary process reclamation using the original authorized input/shell flags. Explicit STOP clears the saved session authorization. No boot receiver, no forced unlock, no automatic discovery or pairing, no restart after Android force-stop. Without a remembered key, process death still requires manual start. `agent_info` and `device_info` work even if ADB is disconnected. The system battery settings remain under user control; on Xiaomi HyperOS set this app to No restrictions and allow background activity if needed. A wake lock increases battery drain and does not guarantee network access in Doze. Wireless debugging can change ports or stop; in that case reconnect manually. The app now stops UI refresh callbacks when its activity is hidden. Device tests remain necessary.

## Compatible local batches (0.2.6)

On the tested Xiaomi 23078PND5G, the custom app_process worker exited with code 137 and ADB disconnected. The precise OEM/runtime cause has not been established. This model now uses `compressed_batch` without starting that worker. All `ui_snapshot`, `ui_batch` and `get_ui_tree` calls support the compatible backend; other devices probe the persistent backend read-only before actions and stop using it after a failure. No action is replayed after an uncertain failure. The compatible backend runs selector matching, guarded taps, back/home, scrolling and page collection locally, reuses a fresh UI tree for adjacent selector steps, returns per-batch timing/counters and stops on ambiguous action selectors or unexpected foreground changes. It still uses the standard `uiautomator dump`, so single-screen acquisition is not guaranteed to be faster. Unicode set_text is explicitly unavailable on this backend. No security settings are changed and no additional permission or APK is required. Physical-device benchmarking is pending.

## Persistent UI worker startup fix (0.2.7)

Crash logs from Xiaomi Android 15 showed `NullPointerException` in `Handler.<init>` called by `AccessibilityInteractionClient.<init>` on the UiAutomation callback thread. AOSP Android 35 constructs that handler using `Looper.getMainLooper()`. The standalone app_process entry point had not initialized the main looper. The worker now initializes and runs the main Looper, with blocking stdin and automation commands on a separate thread. The Xiaomi-specific disable is removed, and the read-only startup probe and no-replay behavior remain. Shell-v2 worker exits report their actual exit code. This is a direct fix of the observed startup crash, not a replacement by compressed dumps. Physical-device verification of the new version is pending.

## UI readiness race (0.2.8)

On the physical Xiaomi Android 15 device, the 0.2.7 worker started successfully and returned protocol 1. An immediate snapshot could return `No active window`, whereas delayed repeated snapshots succeeded. Three snapshots of the same 44-node system UI tree took 257, 6 and 2 ms inside the worker (not MCP end-to-end latency). The root lookup now waits up to two seconds, bounded by the batch deadline. A startup probe that fails only because the window is not ready no longer permanently disables the worker. It reports that no actions ran and retains the worker for the next call. Actual startup crashes still disable the worker for the session, and uncertain actions are never replayed. The new APK still requires on-device verification.

## Event-driven UI observation and live ADB reconnection (0.2.9)

The persistent UiAutomation worker now subscribes to Android accessibility event notifications. Callbacks only increment an in-memory counter; screen text is read on request, not continuously uploaded. `ui_observe` returns a full tree initially and, when passed the previous `observation_id` with identical options, a compact delta if smaller. Apply `upsert` by node `i`, remove indices in `removed`, and replace the base token. A new worker, changed options/window, truncated tree, or missing base returns a full tree. Only the last redacted observation is kept in RAM. `wait_ms` optionally waits for a change; `ui_batch` also supports an `observe` step. Selector waits and default action settling use event notifications with bounded polling/timeouts; explicit settle_ms preserves a fixed delay. Actions still resolve against the live UI, not a stored observation. The compressed backend explicitly rejects observe, rather than claiming to stream. MCP is request/response: no live video tokens, no added model API key, external server, or unsolicited network upload.

The ADB connect button is now usable with an active MCP service. Manual reconnect runs on the same serialized command executor, closes the old UI worker, cleans up the old ADB connection and reconnects only to the explicitly entered loopback port using the existing pairing identity. Intermediate digits are no longer saved while typing. Android still controls the wireless debugging listener and its dynamic port; no port scan, discovery, mDNS or changes to system security settings are introduced. Physical-device testing is pending.
