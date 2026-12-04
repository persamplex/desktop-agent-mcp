# Server-side (v0.14)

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

## Terminal administration

The supervisor now exposes 25 tools, including:

- `agent_terminal(agent, shell='cmd')`: opens a visible CMD or PowerShell terminal.
- `agent_command(agent, command, cwd='')`: runs one CMD command line and returns stdout, stderr, exit code, duration and timeout status.

Both require a v0.20 or newer Windows client and a separate, explicitly granted Full CMD access permission. There is no command-name allowlist; normal CMD syntax is supported. This grants substantial control over the logged-in Windows account and must only be available to trusted administrators via the private, authenticated MCP gateway. Do not expose the supervisor publicly. The command deadline is ten seconds and output is bounded. Interactive input and automatic privilege elevation are not supported. An interrupted or timed-out command may have changed the device; inspect before retrying.

Example: `agent_command(agent="my-device", command="ping google.com -n 4")`.
