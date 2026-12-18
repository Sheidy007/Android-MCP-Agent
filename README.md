# Android ADB MCP Agent

Experimental Android 11+ app (arm64-v8a / x86_64). The app connects to its own adbd using Wireless Debugging on 127.0.0.1, exposes a fixed set of MCP tools, and connects to OpenAI Secure MCP Tunnel. No root, Termux, AccessibilityService, or external ADB host.

## Build

GitHub Actions builds a debug APK and verifies its signature. After a successful run, download the artifact Android-MCP-Agent-debug from the Actions run and extract app-debug.apk. The build has not yet been tested on a physical device.

## Setup

1. Enable Developer options and Wireless debugging. In the app press **Сопряжение через уведомление**. Open Pair device with pairing code in Settings. Without switching apps, expand the agent notification, press **Ввести порт и код**, and reply with the pairing port followed by a space and the six-digit code (e.g. `37123 042193`, using your own values). A successful pairing is reported in the notification. Return to the app; the separate ADB connection port is still entered in step 2. Manual split-screen pairing remains available. The pairing notification expires after three minutes, contains no stored pairing code, and is never available as an MCP tool.
2. Enter the separate Wireless Debugging connection port and press CONNECT. Check the ADB status.
3. Create an OpenAI Secure MCP Tunnel and a dedicated tunnel runtime key. Enter the tunnel ID and key locally on the phone. Never commit credentials to this repository or send them in chat.
4. Give explicit permission for the 30-minute session and, if needed, for remote input. Start MCP and allow its foreground notification.
5. In ChatGPT, add a custom MCP server using the tunnel ID, if the account supports it. Verify the connection with device_info.
6. Stop the session with the STOP button or notification. To revoke pairing, remove the agent in Android's Wireless Debugging settings.

## Security and limitations

The session is user-started and time-limited. The device must be unlocked for UI tools. Remote input is separately authorized. No arbitrary shell execution, root, background auto-start, protected-screen bypass, or credential collection. ADB identity and runtime credentials are held in memory; pairing must be repeated after process death. ADB grants broad shell privileges: use a test device, avoid sensitive screens, and revoke pairing after testing. This prototype has not undergone a security audit. Screen capture and full ChatGPT integration require on-device testing.

Dependencies: [LibADB Android](https://github.com/MuntashirAkon/libadb-android), [OpenAI tunnel-client](https://github.com/openai/tunnel-client), [MCP Go SDK](https://github.com/modelcontextprotocol/go-sdk), Conscrypt, gomobile. Third-party libraries retain their own licenses.

## Tunnel diagnostics (0.1.2)

Enter the full tunnel ID and a runtime key with organization-level Tunnels Read + Use. An optional Platform Organization ID sets the SDK OrganizationID when needed. A successful first control-plane poll is required before the app reports ready. ADB and tunnel errors are distinguished. Diagnostic codes (HTTP status, DNS, TLS, timeout, SDK initialization) are shown locally; no raw HTTP logs or secrets are retained. See [Secure MCP Tunnel documentation](https://developers.openai.com/api/docs/guides/secure-mcp-tunnels).
