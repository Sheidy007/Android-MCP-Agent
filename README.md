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

## Experimental local Binder transport (0.3.0)

In an active user-authorized MCP session with ADB connected, open Android MCP and explicitly activate Local shell. The app starts a shell-UID worker with a one-time random bootstrap token. Binder delivery uses a DUMP-protected provider which only accepts UID 2000 and the pending token. The worker accepts calls only from the original application UID/PID and links its lifetime to the application's Binder lease. There is no TCP listener, no new model API, no boot receiver, and no extra app. STOP, application process death or command timeout terminates the local session. ADB remains available for activation and recovery; while Binder is active, UI tools, shell, screenshots, file transfers and APK installation route through it. Existing authorization flags, file bounds and APK download/signature checks remain in effect. UI controls still require an unlocked, awake device. The local worker cannot read app-private data inaccessible to shell or override SELinux. The public test signing certificate is not used as an IPC trust credential. The implementation is experimental: Binder delivery and process survival after Wi-Fi/adbd shutdown, file descriptors across SELinux domains, and OEM-specific behavior must be validated on a physical device. Do not assume a disconnected ADB port means the local transport is active; inspect `local_shell` and `transport` from device_info.

### Local transport robustness (0.3.1)
Bulk Binder I/O now uses anonymous pipes and concurrent draining rather than app-private file descriptors. The server retains the owner lease and permits the owner UID to stop the session even when Android reports PID zero for the one-way STOP transaction. The worker still rejects all non-owner command transactions. Physical-device validation is required; no guarantee of survival across adbd shutdown or OEM process reclamation.

## Automatic self-ADB port discovery (0.3.2)
The default-on automatic port toggle uses Android NSD to discover `_adb-tls-connect._tcp` and resolves advertisements for at most five seconds. It accepts only addresses assigned to this device or loopback and always connects to 127.0.0.1 with the existing pairing identity. No network port scans, remote ADB connections, automatic pairing, or security settings changes. The app saves the discovered port after authentication; background reconnect uses discovery and the previous saved port as fallback. Manual port entry remains available. Discovery may fail when Wi-Fi or wireless debugging is disabled or the OEM suppresses self-advertisements. The local Binder mode remains experimental and does not require discovery while active. Physical-device verification pending.

## Simplified session controls (0.3.3)
The main screen shows ADB, MCP and local SHELL independently. Connect all starts a foreground MCP session and attempts ADB bootstrap and local Binder activation on the serial executor. If local activation fails the MCP tunnel remains available and the UI shows the failure; local commands can use authorized ADB. The OpenAI fold contains a separate MCP-only start, which neither initiates ADB discovery nor starts local shell; previously connected ADB remains available and manual recovery is possible. Manual ADB port and pairing are separate nested folds under ADB, with all secondary configuration collapsed by default. Stop all terminates the session and disconnects the existing ADB client; stopping MCP also ends its session-scoped shell. No automatic shell activation after process death or reboot. Physical device testing of the Binder transport remains pending.

## UI reliability and latency (0.3.4)
Actions now use a bounded structural quiet period instead of returning on the first accessibility event. Explicit settle_ms is still honored. Fully qualified unique resource IDs use native lookup and refresh, with DFS fallback for ambiguity. Snapshot/delta report changed_during_read. Collect pins the original package, preserves partial pages, rechecks late layouts without replaying scroll, and exposes scroll counts and unverified coverage. Optional scroll_mode=overlap uses a short vertical gesture on an explicit scrollable selector to reduce gaps; it is experimental and does not guarantee list completeness. ADB shell-v2 decoding preserves partial output on EOF and reports unknown exit rather than success; a stream deadline closes the command stream without replay. Local Binder activation verifies UID and protocol. Android 14+ NSD address matching checks all resolved addresses. Existing access controls unchanged. Tests cover decoder framing, partial EOF and caps. UI and Binder physical tests still required.

## Agent UX and UI references (0.4.0)
The ADB fold supports a time-limited user-started pairing notification. It discovers only this device's pairing advertisement, accepts an explicit six-digit RemoteInput reply and never stores the code. Android 14+ uses service-info callbacks for resolution. The older manual path remains. Snapshot nodes include semantic refs, which exclude editable/password text; ambiguous or stale refs fail rather than guessing. Collection optionally accepts row_id and returns exact-content deduplicated rows alongside raw pages. Identical distinct or clipped rows may merge or differ; coverage is not guaranteed. New functions remain subject to existing authorization and foreground-session constraints. Device validation pending.

## Visual observation and system tools (0.4.1)
Six additional MCP tools: system_status, app_info, ui_capture, get_node_screen, get_screen_sequence and open_notifications. ui_capture returns a tree and image together, with package/window rechecked; get_node_screen crops a visible element, checking the selector again. These are adjacent, not atomic reads. get_screen_sequence uses Android's native H.264 screenrecord encoder for an explicit two-second request, with a bounded MP4 and up to three scaled JPEGs returned as MCP image content. It requires the existing Full ADB access and an unlocked awake screen. Temporary files are deleted on normal completion; forced process termination may leave a shell-only temporary clip in /data/local/tmp. No continuous streaming, no new background capture, no additional permissions. open_notifications operates through the authorized UI worker; it is not a background notification reader. Clipboard automation remains subject to Android foreground restrictions; use the existing Unicode set_text rather than reading unrelated clipboard contents. The compressed backend rejects newer features it cannot implement instead of silently ignoring them. Device testing pending.

## Flat dashboard (0.4.2)
The dashboard uses a static diffuse violet background, opaque graphite cards, three independent transport states and a native Canvas connection ring. Green means MCP and local Binder are active, violet indicates startup, amber indicates partial/fallback access, gray means disconnected. Ring animation is stopped when the activity leaves the foreground and honors the system animator setting. Existing tools, authorization, settings, and pairing paths are preserved; secondary settings remain collapsed. No live blur, video background, extra dependencies, or extra permissions.

## Session-scoped local shell recovery (0.4.3)

Connect all or explicitly activate local shell once in a running foreground session. If its Binder worker dies or a dispatched operation times out, the serial transport watchdog establishes a fresh worker using the existing authorized loopback ADB identity and the original session's input/shell flags. Failed activation retries with a bounded 2–60 second backoff (ADB attempts retain their own 15-second throttle); no command is automatically replayed. device_info reports local_auto_recovery and local_retry_ms. MCP-only mode does not activate local shell unless the user requests it. STOP cancels recovery and closes the worker; recovery authorization is memory-only and does not survive process death, reboot, or force-stop. If wireless debugging is off, ADB pairing revoked, or ADB cannot reconnect, recovery waits for the user to restore authorized ADB. This does not enable developer settings or pair automatically. Physical-device validation required.

## Screen-state recovery (0.4.4)

On some Android/HyperOS builds USB configuration changes when the screen locks or unlocks. The system can restart adbd and kill the detached Binder worker in its process group, despite the app's partial wake lock. The active, previously authorized foreground session now receives Binder death notifications, reacts to screen on/off, and temporarily shortens the ADB reconnect throttle. A stale ADB connection is checked with a bounded no-op shell command; recovery uses the existing pairing and loopback-only discovery. No command is replayed. The screen is not woken or unlocked, Android debugging settings are not changed, and no worker is moved out of its system process group. Device info reports interactive state, worker restart count and last measured recovery interval. If the OS disables debugging, connectivity, or kills the foreground service, uninterrupted remote access cannot be guaranteed. The public test signing key remains unchanged.

## SculptForge on Android · 0.5.0

Requires [SculptForge with sculptProtocol 1](https://github.com/Sheidy007/SculptForge/tree/ai-sculpt-session), AI Live enabled, Full ADB and active Local shell. The four tools use the existing shell worker directly. They never start a recording or replay edits via another transport.

1. **sculpt_status** returns the current Part ID, undo state, references, paged Parts and last batch progress. Refresh after switching documents. It can recover an outstanding response from this client by request ID.
2. **sculpt_review** accepts e.g. `{"views":"front left three_quarter","size":384}`. Other presets are right, back, top and bottom. The camera stays in place. For a two-second temporal sample of the phone screen use get_screen_sequence separately.
3. **sculpt_help** accepts `{"query":"stroke_reference"}` for the live schema or a substring for up to 24 names. Use refresh=true after a policy or catalog change.
4. **sculpt_batch** accepts 1–12 steps for one correction. Example selecting a Part after checking its ID in the current document and inspecting the result:

```json
{"batch_id":"inspect-01","steps":[{"tool":"part_select","args":{"part_id":7}}],"views":"front right three_quarter","size":384}
```

Use a fresh batch_id. Each stroke tool and surface_pick requires expected_part_id on the step, next to tool and args. Unknown names and argument types fail preflight. Steps run in order and **do not roll back**. A failed step may have partial effects. Inspect progress.completed, phase and the current scene before continuing. A failed review does not mean the edit failed. Only the final multiview PNGs are forwarded. The last 128 IDs are remembered in service memory only. Avoid concurrent manual bridge calls. Each response is limited to 8 MiB, with up to 5 million base64 characters across three PNGs.

[Подробный план и проверка на телефоне](https://github.com/Sheidy007/SculptForge/blob/ai-sculpt-session/android/AI_SCULPT_PLAN.md). Run tests/SculptClientTest.java with SculptClient.java on Java 17+ and org.json on the classpath. Run Go regression tests with go test ./mobilebridge after resolving dependencies.

### Incremental builds

The Android ADB edition of SculptForge now enables local AI Live by default and respects a saved opt-out. Android MCP permissions are unchanged.

Run `bash build.sh` on Linux with the Android SDK/NDK and Go installed. The Go tools are pinned in go.mod. The build reuses the bridge for Java-only changes after checking the source fingerprint and AAR checksum. Delete app/libs/agentbridge.sha256 to force a rebuild after changing the toolchain environment. Gradle build caching is enabled.

## SculptForge 0.6.0 workflow

With the matching local SculptForge build, use **sculpt_timelapse** on explicit request to publish an H.264 movie in Movies/SculptForge. Default `{"seconds":15}` fits the whole recorded interval into 450 frames. For all edits at adjustable speed use `{"seconds":0,"fps":8}`. Poll `{"status":true}` while running. Only a saved response confirms publication.

**sculpt_review** supports recent=1..3 for captured edits, or center and radius for a focused review. **sculpt_batch** accepts capture=compare or progress with one view and optional checkpoint=true. Changing stage or a destructive merge/remesh/boolean/part_delete requests a recovery copy automatically. [Recording, limits and examples](https://github.com/Sheidy007/SculptForge/blob/ai-sculpt-session/android/PROJECT_FILM.md).

### Guarded sculpt session (0.7)

Use the matching SculptForge ai-sculpt-session build. Get `sculpt_status` first. Pass
`review.version` as `expected_version` on the batch and `active_id` as
`expected_part_id` on each targeted step. Request `compact:true` for a short status.
Inspect `sculpt_help` by exact name before changing a part.

* For strict review, request `neutral:true,sheet:true` with three sets of views,
  `front left right`, `three_quarter back top` and `bottom`. Use the tile's own
  normalized coordinates in a single `frame_pick` step. Only an unobstructed hit
  provides a `pick_id` for `sculpt_move`.
* Run `sculpt_trial` begin, one edit, inspection and accept or reject in separate
  requests. Supply the returned trial_id to resolve it. Recheck the visible scene
  after any manual change. The checkpoint is a separate recovery project.
* `sculpt_stage` is a separate decision. Strict advancement requires seven full
  neutral directions of the same version received by this service, the receipt,
  verified, worst, next_edit and note. Reinspect after a service restart.
* The private journal retains up to 128 recent batches. Duplicate IDs return
  progress without executing. After an uncertain result inspect status and the model.
  If only capture failed, use sculpt_review. Do not resend the edit under a new ID.
* Only when requested, sculpt_timelapse with seconds=15 publishes 450 frames.
  accepted_only excludes rejected and unresolved trial candidates. Set seconds=0
  and fps=1..30 for one output frame per included image.

### 0.8.0 • connection recovery and editing

The activity uses one background ADB status probe. A stale sample displays Проверка. A shell deadline includes opening the stream. Status tools can run alongside a long action. Binder calls are isolated on a bounded pool. A timeout means the outcome is unknown. Inspect the scene, app or file before any retry. The agent never retries an uncertain edit automatically.

For SculptForge use sculpt_status and sculpt_help on the live phone. Start part_detach with preview=true. Use part_bisect before rigging and part_join_copy for selected IDs. Use expected_version and expected_part_id. Request uv_sheet or frame_pick as a single step to receive the actual image.

Device regression checks after installing: observe an idle session, turn the screen off and on, restart wireless debugging while local shell is recovering, open the activity, request device_info during a long read-only command, then STOP. Verify the UI remains responsive, no previous operation is repeated, and no worker starts after STOP.

### 0.8.5 • Screen-off projects

Open the intended project before locking. Start a Full ADB session with Connect all. During that session the foreground agent binds the SculptForge bridge service and keeps its existing partial CPU wake lock. The binding carries no commands, does not open an Activity and ends with STOP. Native status, help, edits, offscreen reviews and timelapse can continue. The phone UI tools still require an interactive, unlocked device. Full ADB is a separate, powerful permission that continues to work while locked. Use only with trusted clients. Battery saving, network loss, force-stop and process reclamation can interrupt work. After an interruption check sculpt_status, pending batch ID and sculpt_review before issuing a new operation. Never automatically repeat uncertain edits. A service binding is not evidence that a project is loaded.

### 0.8.6 • Low-bandwidth previews

Use sculpt_review with watch=true for repeated checks on the same view. Default is one 256px three-quarter view. With SculptForge mcp.3, unchanged versions return only a short status. Changing the angle, restarting the session or inspecting an uncertain edit forces a real image. This is request-based, not a continuous video connection. Omit watch to force a refresh. Use compact=true for sculpt_batch, sculpt_status and sculpt_review to reduce overhead. Specify views and size explicitly for detailed checks. Normal and strict reviews are still available.

### 0.8.7 • Photo workflow with SculptForge mcp.9

Use sculpt_help with query `@` to list task groups. Ask for `@create`, `@reshape` or another group to filter the live device catalog. Only exact tool names are executable. Refresh after upgrading SculptForge.

Use sculpt_status compact=true for a quick summary, then a full status for pin coordinates, recent actions and reference metadata. Use sculpt_review with `{"references":"0 1","zoom":2,"u":0.5,"v":0.4}` to inspect two calibrated reference boards at one scene version. Crops do not count toward the seven full neutral views. For a single model view choose up to 1536 pixels within the transfer budget. For repeated low-cost checks use watch=true. This polls on demand. No background screen recording.

Use a fresh batch_id and expected_version, and supply expected_part_id on surface and UV edits. Re-check status after an interruption. Use sculpt_brief to persist conclusions before handoff.

### 0.8.8 • Review shortcuts for mcp.11

* Use sculpt_review with `{"survey":true}` to receive seven neutral views as three sheets. Each response must match the same version. Inspect every tile before submitting a receipt. Crops cannot earn credit.
* Use `{"delta":true,"watch":true,"wait_ms":3000,"timing":true}` for a single preview. Subsequent calls conditionally poll up to ten times and send a full image, a changed rectangle or an unchanged response. Keep the previous image. For a crop use (crop_x+x)/size and (crop_y+y)/size when picking a pixel. Omit delta for a full frame.
* Use `{"references":"0 1","markers":true}` for landmarks. Query @inspect for surface_contact. After any timeout inspect status before deciding what to do.

### 0.8.8 build 37 • SculptForge mcp.12

The 15 executable task names are observe, inspect, create, reshape, sculpt, select, separate, combine, refine, detail, paint, material, validate, checkpoint and finish. The five original sculpt_* calls remain available. All actions use the same permissions, current catalog and durable journal.

Use observe with `{"references":"0 1 2","focus":1,"zoom":3,"markers":true}` for a single workspace image with an extra detail row. For an edit send a unique batch_id, version and part_id from sculpt_status, a tool from the chosen task and its args. Example for reshape after a current hit
```json
{"batch_id":"anchor-01","version":"<current>","part_id":7,"tool":"sculpt_pin","args":{"label":"rim","pick_id":"<current hit>"},"brief":true}
```
A brief success returns ["ok", active_id, version] and the preview. Use full output for diagnostics and inspection. sculpt_status accepts since_version. A session may process up to 100 steps in a single sculpt_batch within 64 KB and the existing deadline. More than 12 requires an expected version, per-step part guards and a checkpoint. Partial completion is possible. Stop on missing replies, read status and inspect before continuing. A cold launch under keyguard can require opening SculptForge once after unlocking.

### 0.8.9 • SculptForge mcp.13

Use sculpt_review with watch=true, wait_ms=3000 and timing=true. After the first preview, an identical request waits for a new scene revision in one RPC on mcp.13. No image is returned on unchanged timeout. Older builds retain bounded polling. Reissue the watch after each reply. This is a long poll, not a continuous video feed.

On sculpt_status only, start_if_closed=true allows one explicit activity launch if the provider reports that its listener is unavailable. Android may defer the activity until unlock. No lock settings are changed and no edit is replayed.

Build 39 aligns the 15 advertised task groups with executable commands. The legacy @rig lookup remains available through sculpt_help.

Build 40 adds inspect → view_turntable. On SculptForge mcp.18+, use passes=true with yaw and elevation for color, clay and active wireframe under one camera. For topology diagnostics use validate → mesh_check with quality=true.

### 0.8.11 • SculptForge mcp.25

In a running authorized local session with Full ADB enabled, the agent verifies the
SculptForge release signing certificate and the Project.v1 interface before
dispatch. SculptForge verifies the agent UID, user, package and signing certificate
on every transaction. Project RPC runs on a separate serial queue. A shell restart
does not change the endpoint of an in-flight edit. Legacy builds can still use
the shell transport when selected at the start of a request. After a timeout read
sculpt_status and inspect last_batch before continuing. The last selected route is
reported as sculpt_transport (direct_binder or shell_binder). Cold launching the
Activity still needs a live local shell. STOP detaches both transports.

## 0.8.12

One SculptForge writer can run during a file upload staged directly in
`/data/local/tmp/`. Conflicting requests return busy before dispatch.
Install, shell, UI and other destinations remain exclusive. Inspect status
after a timeout and never automatically retry an edit.

`system_status {"trace":true}` includes the last 64 in-memory transport events.
Each entry begins with wall-clock milliseconds and elapsed milliseconds since
boot. Receipt, worker start and return use a local sequence number. Return
means Android handed a result to the SDK, not that the caller received it.
The trace never contains command arguments, output, URLs or credentials.
