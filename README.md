# Desktop Agent MCP

A self-hosted desktop-control hub for explicitly enrolled, locally authorized devices. The Windows client includes a compact settings panel, Dynamic Island activity indicator, native accessibility snapshots, file operations and opt-in full CMD administration.

## Layout

- [windows](windows/) — Windows client, packaging scripts and tests (v0.24).
- [server-side](server-side/) — Dockerized WebSocket hub, MCP supervisor, persistent learning and simulation and structural routing (v0.18.2).
- [android](android/) — Android client (0.18.2), with Reflex, adaptive learning, Learning Lab and optional floating island.

## Engine architecture

See [ARCHITECTURE.md](ARCHITECTURE.md) for the complete data flow, Reflex version history, learning boundaries, route simulation, teaching, and tests.

## Quick start

Build and start the server from `server-side`, then register a device using its interactive administrator menu. Enter your own WebSocket endpoint and generated device key in the Windows client. The supervisor listens on a separate private port; connect your trusted MCP gateway to it.

Read each platform's README for setup details. No personal server address, live device key, user configuration or database belongs in this repository.

## Security

Remote desktop, file access and full CMD execution are powerful permissions. All default to off on a fresh Windows configuration, are saved for a particular server and key, and can be revoked locally. Full CMD access has a separate confirmation and grants the trusted gateway the ability to execute commands with the privileges of the current Windows account. It is not a sandbox. Keep the supervisor bound to localhost or a private network behind your authenticated, access-controlled MCP gateway. Only grant terminal access to administrators you trust completely. Use a trusted private MCP gateway and TLS (`wss://`) for network deployment. The existing challenge-response protocol and broad file access have not undergone an independent security audit. Keep the supervisor private, and keep the server volume and device keys secure.

The upstream Agent Desktop engine is a separate dependency from vercel-labs/agent-desktop. Respect its license and the licenses of the packaged libraries when distributing binaries.
