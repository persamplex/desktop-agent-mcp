# Architecture · Desktop Agent Hub / Reflex

Current release family: Android **0.18.3**, Windows **0.24**, server structural map update **0.18.3**. Versions identify this implementation, not a standardized benchmark.

## End-to-end data flow

```mermaid
flowchart TD
    U[User-authorized goal] --> G[Private authenticated MCP gateway]
    G --> S[Supervisor: task lease and permission checks]
    S --> P[Simulation planner: verified skill graph]
    L[(Persistent skill and structural memory)] --> P
    P --> Q[Bounded action queue]
    S --> Q
    Q --> W[Authenticated WebSocket device link]
    W --> R[Android Reflex executor]
    R --> I[Accessibility observation / adaptive indexers]
    I --> V[Exact guards and fresh target resolution]
    V --> A[One action dispatch]
    A --> C[Postcondition verification]
    C --> R
    C --> S
    S --> L
    I --> M[(Local aggregate metrics)]
    C --> M
    M --> D[Learning Lab dashboard]
    H[Approved foreground app observations] --> T[On-device structural trees and transition graph]
    T -->|Separate local sharing consent; on demand| G
```

## Component map

| Layer | Implementation | Responsibility |
|---|---|---|
| Hub | server-side/remote_actions.py | authenticated device queue, active tasks, leases, timing traces, volatile action state |
| MCP | server-side/supervisor.py | platform tools, validation, bounded Reflex workflows, live streams and skill planning |
| Android link | HubService.java, Wire.java, LiveWire.java | authenticated transport, heartbeat, action delivery, live frame deltas |
| Observation | PhoneAccess.java, PageReport.java | accessibility tree, exact selectors, page reports, cache, live stream, protected-window checks |
| Reflex | PhoneAccess.java | 1–8 guarded local operations, event-driven waits, fresh target verification, no retry after dispatch |
| Browser | PhoneAccess.java BrowserMission | explicit HTTPS URLs, bounded fast/deep scan, optional marker-only partial observation, verified scroll |
| Structural memory | UiAtlas.java, ui_atlas.py | scoped allowlisted structural nodes, observed transitions, element feedback |
| Skills | ui_skills.py | guarded verified navigation recipes, parameter redaction, replay, decayed reliability |
| Simulation | mental_simulation.py | bounded uniform-cost search (A* with zero heuristic), ranked distinct routes, risk-adjusted latency and heuristic confidence |
| Adaptive indexer | AdaptiveStats.java | per-app/per-operation native, tree and focused-field measurements; bounded read exploration and smoothed ranking |
| Structural learning | AppMap.java, LearningActivity.java | approved foreground apps, stable native UI trees, context support, observed transitions and local controls |
| Context routing | app_map_planner.py, PhoneAccess.java | historical route alternatives and guarded one-click structural replay |
| Dashboard | LearningActivity.java, BottomNavigation.java | real per-app latency, search yield, verified action quality, clear/disable controls, fixed navigation |
| Windows | windows/ | native accessibility, locally authorized file/terminal control; Android learning changes do not imply Windows parity |

## Learning evolution

- V3–V5: exact-label execution, local batches, event-driven waits, guarded postconditions, compact page reports and bounded stale recovery.
- V6: on-device HTTPS browser missions.
- V7: scoped live accessibility frames, delta updates, stale reference rejection.
- V8: structural Atlas, allowlisted labels and bounded state/edge retention.
- V9: observed element reliability, feedback-ranked suggestions (no fuzzy automatic clicks).
- V10 / Android 0.14–0.14.1: verified skills, parameterized search fields, composition, persistent server learning DB, exact replay evidence.
- V11 / 0.15: deterministic browser strategy switching and explicit partial-read diagnostics.
- 0.16: adaptive per-app resolver ranking, observed metrics, local Learning Lab.
- 0.16.1: fixed icon navigation.
- 0.17: ranked counterfactual route simulation and opt-in human clock demonstration hints.
- 0.18: persistent app-scoped structural trees, context-family volatility, automatic foreground observation, on-demand MCP graph access and guarded contextual replay. Replaces clock teaching UI.

## Route simulation

The graph nodes are **exact visible markers and selected flags**, not complete models of a UI. Edges are guarded recipes with observed postconditions. The planner considers up to three distinct executable sequences, at most eight steps and 4096 search expansions and 8192 enqueued candidates. Ranking combines measured duration with a penalty proportional to negative log of the decayed reliability estimate. Confidence is a heuristic product of edge estimates; it is **not** a calibrated probability. The search does not invent unknown actions or run trial clicks. Execution still requires a user-authorized goal, an exact current precondition, and every postcondition. A failed or ambiguous step stops the route; no automatic retry after dispatch.

`android_skill_plan(..., include_demonstrations=false)` returns ranked alternatives without execution. `android_skill_run(..., include_demonstrations=false)` executes the best verified route. Optional approved demonstration hints are excluded by default. When explicitly enabled, they carry a conservative fixed heuristic confidence and an extra cost penalty; they cannot become a verified skill until a fresh guarded execution verifies all transitions. A known skill may be combined with others for a previously unseen goal. Plans may be incomplete due to limited evidence or search budget.

## Continuous structural memory (0.18)

Local setup (0.18.1): continuous structural learning, adaptive resolver learning and on-demand map sharing are enabled by default, including a one-time migration from 0.18.0. No app picker is required. Only eligible launchable apps and conservative native UI controls are observed; package and sensitive-content filters still apply. The local switches remain revocable and their changes persist. An authenticated, locally authorized hub task is still required for map export. No repeated manual teaching session is required. Observations are event-driven, foreground-only, unlocked-screen-only and bounded; no periodic background polling. Known native controls may be learned during manual use or agent navigation. The old clock-teaching interface is removed; legacy local teaching preferences are cleared, not migrated.

Each app/version has exact structural states, parent/child IDs, a coarse context family and action-to-state edges. A node ID depends on fixed-vocabulary semantic label, native role, recognized static resource identity and structural ancestors, not a screen coordinate or ordinal position. Unrecognized IDs and arbitrary labels are discarded. WebView/compositor, scrollable content, message/feed/list, account, editable and sensitive subtrees are excluded before storing; exact recognized Chrome native menu containers are exceptions. Unknown/custom UIs may yield incomplete or empty maps. Generic labels and resource filters are conservative heuristics, not a guarantee of sensitivity classification.

- Capture at most 500 visited nodes, depth 26, 48 retained nodes; incomplete sanitized frames can be stored as advisory states; orphaned ambiguous branches are removed, and partial states cannot authorize replay. Repeated state visits or observations spaced at least 15 seconds apart increase support; a content-event storm does not count as many visits.
- State-local support and context-family support use smoothed counts. A menu-only control is not penalized merely for being absent from the main toolbar. Controls varying between similar context states have lower support. Global support is separate descriptive evidence. Exact state identities remain strict for action guards.
- Transitions require a uniquely matched known action in the last observed same-window state followed by a different same-app state within four seconds. This is observation, not proof of cause. Stale click associations are discarded; screen off or context loss resets transient associations. Observed outcomes and confirmed replay successes/failures are separate. Contradictory outcomes block replay.
- App maps are private local preferences, at most 48 apps, 20 states per app, 48 nodes per state and 64 edges per app, with 30-day expiry and invalidation on app version change. Uninstalled/excluded apps are removed during pruning. App version lookups are cached for at most 30 seconds; exact replay guards remain mandatory. Clear all maps or disable learning and sharing in Learning Lab. The graph is not uploaded automatically; the existing hub's action-result queue transiently transports it only on an explicitly authorized request.

### MCP workflow

1. `android_app_map_list`: catalog of learned locally approved apps.
2. `android_app_map_read(package_id)`: historical trees, parent IDs, candidate/stable controls and likely submenu transitions even if another app is foreground.
3. `android_app_map_current(package_id)`: exact fresh structural state of the foreground app, no clicks.
4. `android_app_map_plan(package_id,start_state,goal_state)`: up to three candidate routes, at most four clicks; no execution.
5. `android_app_map_run(package_id,start_state,goal_state)`: explicitly authorized route only in known benign apps (Chrome, supported Clock and Calculator). Requires two observations, stable controls/states, no conflicting observed outcomes, and fresh exact state and target before each single native click. The entire expected state must be verified; no coordinates, guessed clicks or retries after uncertain dispatch. Stops on mismatch or permission loss. This is not permission to execute a suggested route autonomously. For other approved apps maps are advisory; the agent must inspect the current UI.

This feature does not replace Reflex/Atlas or the existing verified-skill graph. It provides richer context and a separate safer routing interface; older label-only skills do not become context-verified automatically. On 0.18, Chrome label-only historical skill replay is blocked; use contextual maps or explicitly inspected live actions. No model/API is added.

## Data lifetime and safeguards

- Action queue/task/live state: volatile, bounded, authenticated. Server task lease 120 seconds; ordinary command deadline 10 seconds.
- Server learning: /data/ui-learning.sqlite3 (skills, scores, demo hints 30-day expiry; atlas structural states/edges 24-hour expiry). Control-disabled heartbeats clear server learning, including approved imported hints. Local adaptive metrics are separate.
- On-device Atlas: bounded RAM, opt-in live scope, cleared on disconnect; no raw private screen history.
- Local metrics: private preferences, 24 apps and up to 40 recent successful samples per metric. No text values/URLs/screenshots stored. Disable/clear via UI.
- App maps: locally approved native structural observations and aggregate transition evidence, separate from verified recipes. Local sharing is independently revocable. Legacy 0.17 server demo hints remain subject to existing expiry/clear rules.
- No extra AI API, local neural model, background autonomous actions, or permission bypass is introduced. Existing protected windows, screen-lock and permission checks remain in force.

## Remembered screen-control permission (0.18.1)

Remote screen control still starts off for a new pairing. After local confirmation against an authenticated connection, a private SHA-256 scope bound to the exact endpoint, device identifier and key remembers approval across activity/service restarts. A different pairing clears the saved grant. The switch can be turned off even when disconnected; forgetting the key or revoking Accessibility clears the grant. Disconnect stops control, and reconnect requires authentication; lock/off and protected-window checks still apply. Auto-connect and key storage are independent settings. Previously unsaved 0.18.0 grants require a new local confirmation once. No authentication or OS permission bypass is introduced.

## UI and scheduling (0.18.1)

One-time page entry transitions and ripple feedback respect reduced motion. Learning Lab shows real map counts, eliminates the app picker, and avoids duplicate initial loading. Home polls status every 500 ms rather than 250 ms. Structural scan scheduling favors app switches (220 ms debounce), throttles same-app scans to 900 ms and batches map persistence. These are engineering changes, not a measured speedup.

## Testing

`cd server-side && python -m unittest discover -s tests -p test_mental_simulation.py` exercises composition, alternatives, bounds, demo validation/idempotence/expiration, and memory clearing. Android CI builds and verifies the APK; live UI teaching and timing must be checked on a real device. Workload, cache, network, OS scheduling and foreground state affect measured times; no controlled accuracy or speed guarantee is implied.

`cd server-side && python -m unittest discover -s tests -p test_app_map_planner.py` covers route composition, candidate isolation, conflicting outcomes, unstable controls, failures, unsafe labels, unknown states and bounds. Android real-device validation is still required for app-specific native-tree coverage and click-event attribution.

## 0.18.2 — broad native navigation coverage
Generic fixed-vocabulary content descriptions, native leaf controls and recognized static navigation IDs cover app chrome independent of package, including social/messaging navigation. No arbitrary user content or message text is retained. Breadth-first bounded scanning prioritizes shallow toolbar/tab controls; large trees may yield partial advisory states, which never authorize replay or transitions. Separate coverage statuses distinguish mapped apps from scans with no safe controls. Background event storms are throttled; one bounded retry for sparse/limited observations. MCP package validation accepts normal dotted package IDs. The 48-app retention cap and sensitive/protected exclusions remain. Actual coverage depends on the Android accessibility tree; not every app exposes readable navigation. No guarantee of full maps or recognition of every control.

## 0.18.3 — submenu and parent/child learning
Native clickable rows may expose a single fixed navigation label on a bounded descendant. The scanner rejects editable, sensitive, web and content branches, nested interactive controls, ambiguous labels and unknown labels. A compact group of distinct fixed labels can form a synthetic menu/tab parent with child IDs independent of coordinates. Small native ScrollViews may yield a menu only with multiple distinct strong menu labels and a sufficient known-row ratio; RecyclerView/ListView/chat feeds are still excluded. Unknown rows are discarded, never stored. Inferred nodes are advisory only, cannot authorize replay or be used as automatic click sources, and the server planner also excludes them from executable routes. A known native opener can still have an observed transition to the inferred menu state. Learning Lab renders the stored parent/child tree with inferred labels marked. Fresh observations renew transient click attribution without artificially incrementing visit counts. The rules are conservative: unfamiliar or ambiguous menus can still be skipped. Live validation is required to establish actual Telegram menu coverage.

## Adaptive task preflight (server prototype)

Start a user-authorized Android task using `android_task_prepare(agent, package_id)`. It opens one task lease and retrieves a bounded structural map from the phone only if local learning and sharing allow it. The response is historical, not a live snapshot, and contains a strategy hint and controls/transitions. Optionally supply observed start/goal state IDs to compare routes. The agent must choose; preflight dispatches no input.

- `guarded_map_candidate`: supported benign app and candidate route; confirm actual current state and invoke `android_app_map_run(..., auto_task=false)` only when authorized.
- `inspect_then_reflex`: use fresh exact UI observations, construct a bounded guarded `android_reflex_chain(..., auto_task=false)`, and verify every mutation. Social app maps remain advisory. Never persist search values, contacts or message content as reusable skills.
- `manual_observe`: no usable memory; inspect and proceed manually if authorized. After failed/uncertain execution, inspect current state before continuing; never blindly repeat a dispatched step.

Always call `agent_task_end` with the returned task ID. This prototype does not automatically upgrade external MCP connector tool catalogs, implement full social-app skill replay, or change Android permissions.

## Adaptive goal runner V2

`android_adaptive_run` accepts a structured, explicitly authorized navigation goal. It owns one bounded task lease, reads locally approved structural memory, chooses an executor, and closes the lease. `structural_state` uses current exact state and the learned guarded map in supported benign apps; `verified_skill` uses existing guarded recipe composition. `open_chat` is a first parameterized specialization for the English Telegram UI: select the observed search control, execute local Reflex search, require exact unique fresh result and verify the opened header. A rejected or ambiguous mutation stops; an accepted type with a failed postcondition may continue only if fresh evidence verifies the query and unique result. No message sending or stored contact names. `resume=true` supports inspecting current foreground and proceeding from a verified checkpoint. The result returns `needs_agent`, reason and timing, not message content. Aggregate per-app resolver outcomes only (variant, counts, timestamp) are retained for 30 days, subject to map-sharing authorization, active lease and existing memory-clear behavior. They rank Reflex vs verified reference search on future invocations. Arbitrary social UI paths remain advisory and unknown workflows require agent inspection. No implicit background execution, no change to local permissions. Agent invocation count differs from internal device commands.

## Shared execution feedback V3

The shared feedback layer is independent of UI operations. It classifies completed guarded operations as verified, recovered, blocked, uncertain, verification_failed or failed. The contract returns whether fresh observation is needed and never authorizes repeating a dispatched input. A successful guarded step is not proof of an external transaction. Route ranking combines verified outcomes, failure counts and latency. Aggregate rows are scoped per enrolled device, package, operation class and fixed strategy; names, URLs, text, coordinates and element references are never retained by this layer. Writes require an active task and a fresh approved map read, expire after 30 days, and participate in memory clear. Existing Telegram history seeds ranking until common history exists. Browser origin checks remain strict; a verification failure is not a successful load. This layer does not implement autonomous action discovery or weaken client permission checks. Windows native controls retain their existing execution mechanism.

### V3 integration and limitations

`android_task_prepare` includes the shared aggregate feedback for all five operation classes when the phone allows map sharing. The existing `android_adaptive_run` uses that ledger for Telegram resolver ranking. `android_browse`, `android_reflex_chain`, `android_app_map_run` and `android_skill_run` report the same outcome envelope; standalone guarded tasks record after an approved map read (if supported), while nested calls defer recording to the parent where applicable. `android_execution_feedback` exposes only aggregate history. Chrome still uses its existing strict local verifier; its new feedback is diagnostic and does not by itself resolve URL mismatch or enable automatic alternate browser execution. Windows does not yet have equivalent shared adaptive persistence. The next extension point is a typed, locally verified route adapter rather than arbitrary UI replay.

## Android adaptive planner V4

`android_adaptive_run` accepts typed navigation goals: `open_chat`, `open_url`, `structural_state`, `navigate_label`, and `verified_skill`. The shared planner selects a supported strategy from aggregate history. Chrome can check the current page before navigation following a verification failure, and after a failed launch it performs observation only. The read-only fallback requires the exact native Chrome address-bar identity, same-window expected visible marker, and a second matching address read. It verifies displayed address and marker, not arbitrary page contents or the transport independently. It never accepts a different host, path, or query as equivalent. Legacy strict browser missions retain their existing contract. Explicit resume never relaunches. Structural label resolution accepts only a unique reachable stable target in existing guarded replay packages; the device still verifies every edge. Unknown goals return needs_agent. No new access rights, unbounded action generation, or Windows changes. The common history excludes private parameters. On existing Android clients this implementation is server-side; no APK upgrade is needed for these goals.

## Android 0.19.0 WebMap V1

WebMap extends local structural memory, not browser history collection. It learns only during an explicitly authorized browser mission on the exact verified HTTPS destination, with structural and adaptive learning enabled. A complete visible WebView scan contributes fixed navigation labels only; sensitive branches, editable fields, arbitrary page text, accounts, URLs, paths, queries, pixels and selectors are never persisted by WebMap. The site key is a device-local HMAC of the origin. Distinct origins stay isolated; maximum 32 origins, 12 shapes and 24 advisory scroll edges per origin, 30-day expiry. Verified observations strengthen a shape; distinct shapes after verified scrolls can be recorded as advisory transitions. Two deep-scan successes with a sufficient margin select deep scan earlier on later visits, without relaxing exact origin verification. This is observation strategy learning, not an unrestricted web action compiler. Local clear deletes WebMap and rotates its key; local sharing applies to explicit per-origin requests and learning telemetry. Native AppMap remains separate. No passive browser history capture, new permissions, arbitrary web actions or Windows changes. Android UI displays aggregate WebMap counts. Server can read a requested site's historical hints after the capability and task checks. Older clients retain existing behavior.

## Android 0.19.1: generic browser verification scopes

Opening a site and reaching an exact URL are different goals. Browser missions keep exact verification by default. Explicit site scope is allowed only for a bare HTTPS root, no scroll and no partial observation. A redirected path or fragment on the identical HTTPS host and effective port must remain stable in the same window for at least 250 ms, have readable non-error web content, and pass a final address check. It reports site_verified=true, url_verified=false, redirected_within_site=true, and same_origin_landing evidence, without returning redirected page text, links or actual URL. It never accepts a different host (including www aliases), scheme or port. WebMap can retain its existing safe fixed navigation vocabulary after verified same-origin landing; private URL components are not persisted. No arbitrary redirect trust or action authority. The adaptive open_url goal selects site scope automatically for a bare root on clients advertising android_browser_scope_v17; paths and queries remain exact. Explicit exact scope overrides auto. Old clients retain exact behavior. Windows unchanged. This supersedes the earlier exact-only browser limitation for site-opening goals.

## Android 0.19.2: WebMap structural coverage

Verified site observations no longer require a known textual navigation label. The client can additionally learn a coarse histogram of fixed, noneditable, nonsensitive visible clickable roles (button, action, container_action, image_action), capped at 3 per category. No arbitrary class names, raw labels, coordinates, input values, raw URL, or private content are persisted. A role-only state is advisory observation evidence, not a clickable selector or executable route; two observations indicate only repeated shape, not semantic identity. Existing protected-branch and incomplete-scan exclusions remain. Diagnostic web_map_learning_status reports a fixed reason for absent learning when local sharing is enabled. Existing observations are retained but v2 shape IDs include the coarse role histogram. Windows unchanged. No server update is required to read the new fields via android_web_map_read or android_browse.
