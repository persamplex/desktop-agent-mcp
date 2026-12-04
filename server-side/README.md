# Server-side (v0.13)

Requires Docker and Docker Compose.

```sh
docker compose up -d --build
docker exec -it desktop-agent-hub python server.py
```

The interactive menu lists, registers, revokes and deletes devices. Option 5 reveals the API key for a selected active device after confirmation. The equivalent administrator command is:

```sh
docker exec -it desktop-agent-hub python server.py show-key DEVICE_NAME
```

Key display is intentionally restricted to an interactive terminal; it is not exposed as an MCP or HTTP endpoint. Never copy device keys into logs, source control or shared chat. Device registration data resides in the persistent Docker volume. It contains sensitive credentials and must be protected.

The compose file binds the WebSocket server and MCP supervisor to localhost by default. Configure a TLS reverse proxy for remote device connections at `wss://your-host.example/agent`. Keep the MCP endpoint `http://127.0.0.1:18767/mcp` private, accessible only to your trusted gateway. Neither service should be exposed indiscriminately to the Internet.

Health check: `curl http://127.0.0.1:18766/health`.

The server comprises the WebSocket hub (server.py), MCP tools (supervisor.py), temporary command queues (remote_actions.py), shared cryptographic protocol (protocol.py), and container startup (start.sh). Supervisor supports native snapshots, element references, batch operations, activity/task status, and explicit local-file read/edit with user permission.
