# Desktop Agent MCP

**A self-hosted, accessibility-first device automation hub with persistent UI learning.**

Desktop Agent MCP connects an authorized MCP client to enrolled Android and Windows devices. Its goal is to make everyday device tasks faster and more reliable by learning reusable navigation structure instead of rediscovering the same screen on every request.

## Why this project exists

Most screen-based agents repeatedly inspect an entire interface to find a button or menu. This wastes model context, increases latency, and makes familiar tasks unnecessarily expensive. Desktop Agent MCP treats the interface as a learnable, app-specific graph: stable controls, screen states, parent/child relationships, and verified transitions can be reused across tasks.

### Android: structural learning and Reflex

- **Native accessibility:** observe eligible foreground app controls through Android Accessibility, including pages, menus, submenus, and structural relationships.
- **Compact app maps:** filter transient and sensitive content before storing stable navigation nodes. Observe repeated visits and transitions to distinguish durable controls from context-dependent ones.
- **Adaptive ranking:** use observed latency, support counts and verified action outcomes to rank candidate controls and routes. Maintain separate evidence for different apps and operations.
- **Route reuse:** retrieve relevant structural context for an authorized goal, rank known paths, and execute a short guarded sequence with fresh target checks and verified postconditions.
- **Reflex:** combine bounded local actions and event-driven waits to reduce repeated model-to-device round trips. Unknown or ambiguous interfaces fall back to fresh inspection rather than guessed clicks.
- **Learning Lab:** inspect map coverage and aggregate measurements, and disable or clear learning locally.

```mermaid
flowchart LR
    A[Authorized task] --> B[Relevant app map]
    C[Accessibility tree] --> D[Structural learning]
    D --> B
    B --> E[Route planning]
    E --> F[Guarded Reflex execution]
    F --> G[Verify outcome]
    G --> D
```

### Embedding-assisted routing: development direction

The next research direction is an E5-style embedding retrieval layer over sanitized UI structures and route descriptions. Instead of repeatedly sending an entire screen or app tree to a language model, retrieve the most relevant stable options for the current goal. Downweight variable content, preserve app-specific control identities, and refine ranking from verified outcomes over time. Semantic retrieval should help select candidates, not authorize actions; exact current-state checks and user authorization remain required.

The intended performance target is to reduce repeated familiar tasks from roughly 10–15 seconds of first-time exploration to about 1–2 seconds of local execution after a model decision when a verified route is available. These are **design targets, not measured benchmark results**. E5 integration and speed/accuracy gains require real-device validation. The current implementation uses structural maps, guarded routes and adaptive aggregate feedback; it does not depend on an additional neural model.

## Current implementation

| Component | Purpose |
| --- | --- |
| [Android](android/) | Reflex, adaptive learning, Learning Lab and optional floating island (0.18.3) |
| [Windows](windows/) | Native accessibility snapshots, compact settings, activity indicator, file operations and opt-in CMD administration (0.24) |
| [Server](server-side/) | Dockerized WebSocket hub, MCP supervisor, persistent route learning and simulation (0.18.3) |

See [ARCHITECTURE.md](ARCHITECTURE.md) for verified route planning, execution boundaries, data lifetimes, tests, and version history.

## Quick start

Build and start the server from `server-side`, then register a device using its interactive administrator menu. Enter your own WebSocket endpoint and generated device key in the compatible client. The supervisor listens on a separate private port; connect your trusted MCP gateway to it.

Read each platform's README for setup details. No personal server address, live device key, user configuration or database belongs in this repository.

## Safety and privacy

Control is for explicitly enrolled, locally authorized devices. Android structural learning observes eligible foreground controls and excludes sensitive or variable subtrees; map sharing is separately revocable. A learned route is not permission to execute it. Fresh target validation and postcondition checks are required, and uncertain actions must not be blindly repeated.

Remote desktop, file access and full CMD execution are powerful permissions. All default to off on a fresh Windows configuration, are saved for a particular server and key, and can be revoked locally. Full CMD access has a separate confirmation and grants the trusted gateway the ability to execute commands with the privileges of the current Windows account. It is not a sandbox. Keep the supervisor bound to localhost or a private network behind your authenticated, access-controlled MCP gateway. Only grant terminal access to administrators you trust completely. Use TLS (`wss://`) for network deployment. The existing challenge-response protocol and broad file access have not undergone an independent security audit. Keep the server volume and device keys secure.

The upstream Agent Desktop engine is a separate dependency from vercel-labs/agent-desktop. Respect its license and the licenses of packaged libraries when distributing binaries.
