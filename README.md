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

## Persistent signing
Use repository Actions secret ANDROID_SIGNING_CONFIG (JSON: keystore_b64, alias, password) with the same PKCS#12 private key. Do not commit the key. CI produces an unsigned intermediate, then verifies the pinned signing certificate before publishing an installable APK as a release asset. A missing or different key fails the signing step. The first transition from earlier randomly signed APKs may require reinstall; afterwards preserve the application ID, key and increasing versionCode.
