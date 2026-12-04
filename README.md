# Desktop Agent MCP

A self-hosted desktop-control hub for explicitly enrolled, locally authorized devices. The Windows client includes a compact settings panel, Dynamic Island activity indicator, native accessibility snapshots and file operations.

## Layout

- [windows](windows/) — Windows client, packaging scripts and tests (v0.19).
- [server-side](server-side/) — Dockerized WebSocket hub and MCP supervisor (v0.13).
- [android](android/) — reserved for the future Android client.

## Quick start

Build and start the server from `server-side`, then register a device using its interactive administrator menu. Enter your own WebSocket endpoint and generated device key in the Windows client. The supervisor listens on a separate private port; connect your trusted MCP gateway to it.

Read each platform's README for setup details. No personal server address, live device key, user configuration or database belongs in this repository.

## Security

Remote desktop and file access are powerful permissions. Both default to off on a fresh Windows configuration, are saved for a particular server and key, and can be revoked locally. Use a trusted private MCP gateway and TLS (`wss://`) for network deployment. The existing challenge-response protocol and broad file access have not undergone an independent security audit. Keep the supervisor private, and keep the server volume and device keys secure.

The upstream Agent Desktop engine is a separate dependency from vercel-labs/agent-desktop. Respect its license and the licenses of the packaged libraries when distributing binaries.
