# Android ADB MCP Agent

Android 11+ (arm64-v8a / x86_64). Local Wireless Debugging ADB and embedded OpenAI Secure MCP Tunnel. No root, Termux or AccessibilityService.

## Setup

1. Enable Developer options and Wireless debugging. Press **Сопряжение ADB** in the agent. Open **Pair device with pairing code** in Settings. Reply with the six-digit code in the agent notification; mDNS detects the pairing port. If discovery fails, reply with the pairing port, a space and the six-digit code.
2. Return to the app. It discovers its own ADB TLS connection port using mDNS; manual ports remain under **Дополнительно**.
3. Enter the full tunnel ID and runtime API key with Tunnels Read + Use. Organization ID is optional. The key can be remembered locally using Android Keystore encryption.
4. Enable screen control if needed, then press **Подключить**. The foreground service has no fixed session timeout. The OpenAI client retries temporary polling failures. Stop with the app or the persistent notification.
5. Associate the tunnel with the appropriate Platform organization and ChatGPT workspace, add it in ChatGPT Plugins, then verify device_info.

## Notes

Screenshots of the agent are always allowed. Do not share screenshots with a revealed API key. Android's own protected windows remain protected. The ADB identity is persisted locally; re-pair if Android revokes it. ADB discovery depends on device/OEM mDNS behavior. Process death or OS termination stops the tunnel; it does not automatically start after reboot. An active connection grants remote MCP access to the explicitly enabled tools. Keep your credentials private.

GitHub Actions builds a signed debug APK. On-device behavior must be verified. Debug signing keys may change between independent CI builds.

[Secure MCP Tunnel docs](https://developers.openai.com/api/docs/guides/secure-mcp-tunnels).
