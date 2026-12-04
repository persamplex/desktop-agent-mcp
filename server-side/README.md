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

The Windows tool set includes:

- `agent_terminal(agent, shell='cmd')`: opens a visible CMD or PowerShell terminal.
- `agent_command(agent, command, cwd='')`: runs one CMD command line and returns stdout, stderr, exit code, duration and timeout status.

Both require a v0.20 or newer Windows client and a separate, explicitly granted Full CMD access permission. There is no command-name allowlist; normal CMD syntax is supported. This grants substantial control over the logged-in Windows account and must only be available to trusted administrators via the private, authenticated MCP gateway. Do not expose the supervisor publicly. The command deadline is ten seconds and output is bounded. Interactive input and automatic privilege elevation are not supported. An interrupted or timed-out command may have changed the device; inspect before retrying.

Example: `agent_command(agent="my-device", command="ping google.com -n 4")`.

## Android tools and MCPJungle

Call `agents_list` to select the enrolled device. It reports the tool namespace and control readiness. Keep using `agent_*` for Windows. For Android, use `android_status` for connectivity and permission diagnostics, then choose from these tools.

| Request | Android tool |
| --- | --- |
| Find and launch an installed app | `android_list_apps`, `android_open_app` |
| Observe the current app | `android_screen_info`, `android_snapshot`, `android_screenshot` |
| Find labels without transferring a full UI tree | `android_find_elements` |
| Interact with an element or observed screen point | `android_click_element`, `android_type_text`, `android_tap` |

App listing and launching require Android client 0.2 or newer. Filtered element search and the faster polling interval require client 0.3. On 0.2, use `android_snapshot` to obtain element refs. A successful `android_open_app` response confirms that Android observed the selected package in the foreground.

Register the private Supervisor endpoint using the MCPJungle registry on the same host. Set the registry URL to match your installation. For an existing registration, keep its name and endpoint, and refresh its tool list after updating Supervisor. Use `--force` when you intend to replace that existing registration.

```sh
mcpjungle --registry http://127.0.0.1:8080 register \
  --name desktop-supervisor \
  --url http://127.0.0.1:18767/mcp
mcpjungle --registry http://127.0.0.1:8080 invoke desktop-supervisor__android_status \
  --input '{"agent":"mobile"}'
```


## Required task sessions

For Android and Windows, call agent_task_start before running control commands. Save the returned task_id and call agent_task_end when done, including on failure or cancellation. Accepted commands renew the 120-second lease. Device status and animation previews are available outside a task.

Prefer android_observe on Android 0.4 or newer. It attempts standard accessibility observation, retries with a wider scan that can match resource IDs, and then returns an MCP image if no usable elements are found. Pass screenshot_fallback=false for accessibility-only results. A protected or changed foreground window prevents automatic capture. Inspect any returned image before choosing a tap coordinate.

### Android 0.5 fast path

The hub negotiates an event-driven pending WebSocket reply with Android 0.5. Enqueue wakes the connection through a local Unix datagram; if notification is unavailable, the next bounded heartbeat handles the request. Older clients are unchanged. `android_batch` runs up to five exact-label steps on the phone and `android_snapshot` supports optional revision-based subtree patches. Keep the existing task session and foreground/permission guards.

### Android 0.6 diagnostics

`android_trace(agent, limit=60)` reads bounded metadata-only timing events from the hub (volatile IPC storage, up to 24 hours / 2000 rows). Compare enqueue/dispatch/device_result/return timestamps and between_calls_ms. The between-call interval includes model, orchestration, gateway and transport overhead; it is not direct model inference timing. Device timing and step timing arrive with 0.6. Use up to eight known steps in android_batch with optional expected labels and wait_ms; the total ten-second hub deadline still applies.

### Android 0.7 local executor

`android_scroll` scrolls once; `android_batch` and `android_execute_goal` support `scroll` and bounded `seek`. The executor uses explicit structured plans, not a local LLM, and needs no external API. A seek scans after each gesture and returns only after finding the label or hitting the limit; it does not click. `android_execute_goal` accepts either explicit steps or a user-authorized saved recipe. Opt-in `remember_as` stores verified recipes in the hub SQLite database, never typed text. `android_workflows` lists recipe names. No autonomous or background actions; task lease, foreground and control guards still apply.

### Reflex V4 (Android 0.8)

`android_reflex_chain` runs one explicitly authorized structured chain (1–8 steps, ten-second command deadline) with a single MCP call, optionally owning and closing its task lease. `expect` is required for strict click/type; `require_visible`, `skip_if_visible`, `abort_if_visible` are local guards. Uncertain screen state fails closed. Re-resolve a stale node before dispatch; never retry a dispatched input. A strict scroll must report movement. Results include step timings, conditional skips and a failed-step record with dispatch status. No external API or local LLM. No background actions.

### Android 0.9 page reports

Use `android_page_report` (or `android_snapshot(compact=true)`) for a bounded flat list of observed actionable refs and visible text. The ordinary snapshot retains the full tree by default. `android_click_element` and `android_reflex_chain` return compact inspections by default on 0.9; pass `compact=false` to retain the hierarchy. Reflex chains now request a final inspection by default, including failures when safe. Older clients return their original tree. Plan a bounded chain from the report; do not assume invisible or unscanned elements exist. No additional model or external API is required.

### Reflex V6 browser missions (Android 0.10)

`android_browse(agent,pages,auto_task=true)` runs up to three explicit HTTPS page reads on the Android client in one command. Each page contains `url`, optional `expected_text`, and `scrolls` (0–3, max four across mission). Returns local visible-text samples and observed link labels, address verification, page timings, partial results and mission wall time. No external model or browser API, no arbitrary auto-clicks. Exact visible address required; redirects/hidden toolbar may block verification. Existing time limits apply, and a partial read is not proof of the entire article.

### Reflex V7 live UI (Android 0.11)

Start an ordinary authorized task, open one app, then `android_live_start(agent,task_id,package_id,seconds=60)`. `android_live_read` gets current compact element IDs and states directly from the volatile server cache; `since_revision` requests a delta when available, `wait_ms` optionally waits for a new frame. `android_live_click` accepts a selectable ID only from its current ready revision and revalidates the live target locally. `android_live_stop` or task end clears the cache. Stream is opt-in, one package, bounded TTL, no editable values or screenshot, no stream history. Busy, stale and out-of-scope states are not selectable. Updates are acknowledged deltas over the existing authenticated heartbeat, not unsolicited messages to an LLM. Device scans are bounded and pause during commands; partial scan flags are meaningful. Use verified Reflex chains for multi-step execution.

### Reflex V8 UI Atlas
`android_live_start(...,learn=true)` explicitly opts one app into structural learning while the task is active. `android_atlas_read` provides up to 16 previous structural states and observed click transitions; `android_live_suggest` ranks fresh live controls, including generic Persian aliases, without automatically clicking. `android_atlas_clear` clears server and device memory. Server cache is volatile, bounded to 12 apps per device, 16 states per app, 128 edges, 24-hour TTL, and no notification contents, input values or raw screen history. No inferred action is dispatched from the atlas. Transitions are observations, not proof of causation. No automatic discovery of background screens.

### Reflex V9 outcome scores
Default structural learning on V9 scoped live sessions (`learn=false` disables). `android_live_click` accepts optional `expect`, `expect_selected`, `wait_ms`; native acceptance alone is not success. `android_atlas_read` includes per-generic-control outcome counts and smoothed reliability. `android_live_suggest` uses history as a weak tie-breaker after name similarity; exact matches always beat fuzzy candidates. No background collection or automatic execution of learned routes. Scores are volatile, 24-hour TTL, max 256 per device, and cleared with atlas memory. Stale/ambiguous targets are not negative evidence; unverified expected state is weak evidence, not proof of wrong click.

### V10 persistent structural memory and skills
Sanitized atlas states, edges, score aggregates and verified generic navigation recipes are stored in /data/ui-learning.sqlite3 (override HUB_LEARNING_DB), with 30-day expiry. Live frames, task consent and action jobs remain volatile. Automatic training on successful strict chains is limited to fixed safe generic controls in clock, calculator and Chrome and requires a newly verified postcondition for each mutation. learn_skill=false opts out. `android_skill_list`, `android_skill_plan`, `android_skill_run` list, predict and execute explicitly requested bounded routes using exact starting/goal markers, time and recency-weighted reliability. Parameterized final search-field input uses $value, never saves its literal. Revalidate each step; stop on ambiguity or failure. Atlas clear also removes persistent skills. No background collection or autonomous arbitrary-app exploration.

### 0.14.1 stabilization
A successful exact replay of previously verified guarded recipes is eligible for a composite skill and refreshes reliability. The saved recipe must match the concatenated historical steps and every live step must verify. New recipes still require newly verified postconditions. Parameterized focused-editor typing requires a compatible Android client. No automatic execution from history without a requested goal.

### 0.15.0 local browser recovery
`android_browse` supports `allow_partial` per explicitly public page, with a nonempty `expected_text` and compatible V12 client. Default is false. Fast/deep strategy switching is automatic. Partial results are flagged `ok=false`, `url_verified=false` and include reasons and elapsed times. No automated interaction on uncertain pages. Existing callers and clients remain compatible.

### 0.17 — mental simulation
`android_skill_plan` ranks up to three distinct bounded routes by latency and heuristic reliability; `android_skill_run` executes the best authorized route. `android_demo_import` imports reviewed local clock hints, excluded from default plans. `include_demonstrations=true` enables explicitly requested candidate validation; fresh transition evidence is necessary for promotion. See [architecture](../ARCHITECTURE.md) for boundaries and tests.

### 0.18 — contextual app maps
`android_app_map_list`, `android_app_map_read`, `android_app_map_current`, `android_app_map_plan`, `android_app_map_run` use the locally approved on-device graph. Historical plans are advisory; only known benign navigation can be executed and every fresh state, target and postcondition is guarded. See [architecture](../ARCHITECTURE.md).

### 0.18.2
Fix dotted Android package validation; partial structural states are advisory only. Regression tests cover Telegram/Instagram/Chrome IDs and partial-state execution rejection.

### 0.18.3
Inferred structural rows are explicitly excluded from executable plans, even when repeated observations make them stable. They remain available as advisory map knowledge.
