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
