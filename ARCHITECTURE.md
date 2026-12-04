# Architecture · Desktop Agent Hub / Reflex

Current release family: Android **0.17.0**, Windows **0.24**, server simulation update **0.17**. Versions identify this implementation, not a standardized benchmark.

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
    H[Explicit user clock teaching] --> T[Local reviewed tab hints]
    T -->|Approved import only| L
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
| User teaching | Teaching.java, LearningActivity.java | local explicit 60-second clock-only demonstration, review and approval, candidate edges |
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

## Route simulation

The graph nodes are **exact visible markers and selected flags**, not complete models of a UI. Edges are guarded recipes with observed postconditions. The planner considers up to three distinct executable sequences, at most eight steps and 4096 search expansions and 8192 enqueued candidates. Ranking combines measured duration with a penalty proportional to negative log of the decayed reliability estimate. Confidence is a heuristic product of edge estimates; it is **not** a calibrated probability. The search does not invent unknown actions or run trial clicks. Execution still requires a user-authorized goal, an exact current precondition, and every postcondition. A failed or ambiguous step stops the route; no automatic retry after dispatch.

`android_skill_plan(..., include_demonstrations=false)` returns ranked alternatives without execution. `android_skill_run(..., include_demonstrations=false)` executes the best verified route. Optional approved demonstration hints are excluded by default. When explicitly enabled, they carry a conservative fixed heuristic confidence and an extra cost penalty; they cannot become a verified skill until a fresh guarded execution verifies all transitions. A known skill may be combined with others for a previously unseen goal. Plans may be incomplete due to limited evidence or search budget.

## Human teaching

1. Locally open Learning Lab and choose **Teach a clock route**.
2. Select a supported Clock app. Tap only its Alarm, Timer, Stopwatch and World clock tabs.
3. Return to Learning Lab (or let the 60-second window expire), choose **Review / stop teaching**, inspect the observed tab transitions, and approve or discard.
4. Only with user authorization, use `android_demo_import` to import the approved aggregate hints to the enrolled hub.
5. Plan with `include_demonstrations=true`; test using a separately authorized guarded skill run if desired.

No continuous tracking, screenshot, typed text, notification, arbitrary app content or account activity is retained by this feature. Only known tab names, transition counts and approximate click-to-selected observation time are kept. Capture stops on timeout, leaving the scoped clock, screen-lock/off observation, accessibility interruption, or a remote action. The teaching mode is intentionally limited to supported clock packages; event delivery can miss transitions. Local approval is required before sharing, and a hint is not proof of causal success. Clear local demonstrations in Learning Lab; clear imported server hints via atlas clear (also clears other learning for the device). Approved local hints expire after 30 days, as do imported hints.

## Data lifetime and safeguards

- Action queue/task/live state: volatile, bounded, authenticated. Server task lease 120 seconds; ordinary command deadline 10 seconds.
- Server learning: /data/ui-learning.sqlite3 (skills, scores, demo hints 30-day expiry; atlas structural states/edges 24-hour expiry). Control-disabled heartbeats clear server learning, including approved imported hints. Local adaptive metrics are separate.
- On-device Atlas: bounded RAM, opt-in live scope, cleared on disconnect; no raw private screen history.
- Local metrics: private preferences, 24 apps and up to 40 recent successful samples per metric. No text values/URLs/screenshots stored. Disable/clear via UI.
- Human teaching: local aggregate hints after explicit review, separate from verified recipes. Remote actions interrupt capture.
- No extra AI API, local neural model, background autonomous actions, or permission bypass is introduced. Existing protected windows, screen-lock and permission checks remain in force.

## Testing

`cd server-side && python -m unittest discover -s tests -p test_mental_simulation.py` exercises composition, alternatives, bounds, demo validation/idempotence/expiration, and memory clearing. Android CI builds and verifies the APK; live UI teaching and timing must be checked on a real device. Workload, cache, network, OS scheduling and foreground state affect measured times; no controlled accuracy or speed guarantee is implied.
