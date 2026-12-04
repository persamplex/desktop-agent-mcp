# Android client (0.4)

Build with JDK 17, Gradle 8.9, and Android SDK Platform 35.

```sh
gradle -p android assembleDebug
```

Debug builds install on Android 11 and later. To update an existing release installation, sign the new APK with the same private release key used for that installation. Keep local SDK paths, signing material, and device credentials outside Git.

Register the phone in Desktop Agent Hub. Enter its WebSocket URL and device key, then enable Desktop Agent Hub in Android Accessibility and grant **Allow remote screen control** in the app. Battery exemption and the floating island are optional. Green labels indicate enabled permissions or options in the app.

The Android client checks for commands every 150 ms while control is ready and roughly once per second while control is unavailable. It sends action results without waiting for the next scheduled heartbeat. The server continues to check local control and enrollment for every command.

See [server-side setup](../server-side/README.md#android-tools-and-mcpjungle) for Android tools and gateway registration.


## GitHub Actions

Android source changes on main trigger the Android build workflow. Download the APK and checksum from the DesktopAgentHub-Android artifact. Pull requests also build a debug APK.

A main-branch build publishes an upgrade-compatible release when ANDROID_KEYSTORE_B64 and ANDROID_KEYSTORE_PASSWORD are configured as Actions secrets. Use the existing PKCS12 release key with alias local-agent. Without both secrets the main-branch artifact includes an unsigned release APK for external signing and a debug APK with a separate signing identity. The debug APK installs alongside the production app with a separate package ID.

Call agent_task_start before using control tools and agent_task_end afterward. The floating island shows the active task between commands. Use android_observe for the accessibility pass, a refreshed deeper scan, and then an optional screenshot of the same foreground window.

## Android 0.4.3

Deeper time-bounded accessibility scans for Chrome, compact trees that omit off-screen leaves, local label/resource-ID lookup (including Persian character normalization), and a bounded post-action settling period. Coordinate taps return a fresh inspection as well. A label miss no longer automatically triggers a screenshot; request a screenshot explicitly when needed. These are accessibility improvements, not direct access to Chrome's DOM.

## Android 0.5.0

Event-driven command wake-up when paired with the updated hub, with automatic fallback to the previous heartbeat protocol. The new `android_batch` accepts up to five exact-label steps on the observed app, optionally checks an expected label, stops on ambiguity or failure, and never retries a dispatched click. `android_snapshot` supports a short-lived, event-invalidated cache and optional `since_revision` subtree replacements. If the baseline is unavailable, the window changes, or the tree is truncated, it returns a complete fresh tree instead. No extra permissions, root, or Chrome debugging are required.

## Android 0.5.1

Batch lookup now traverses Chrome's live accessibility tree directly rather than relying on Android's text-search API for virtual web nodes. Exact matching also considers accessible descriptions and editable hints, with Persian and bidirectional text normalization. Read-only waits stop at the first match; mutations require a unique match within a completed bounded scan, a freshly validated target, and the same foreground window. Ambiguity or a truncated uniqueness scan stops the batch without dispatching the click. The result identifies the native or tree resolver. Compatible with the existing 0.5 hub; no additional permissions or screenshots required.

## Android 0.6.0

Local workflows support up to eight known steps in the existing command deadline. Accessibility change events wake local wait/verification callbacks early, with a bounded timer fallback and per-step wait_ms (100–4000). The phone reports UI queue, execution, event wakes and step timing. No extra permissions. Hub trace distinguishes queue, device response, MCP return and between-call idle gaps without storing UI text or typed values. The latter is not a direct measurement of model inference.

## Android 0.7.0

Local deterministic workflows add `scroll` (one bounded foreground swipe) and `seek` (scan, swipe, and rescan until an exact visible label is found, or a bounded limit/deadline is reached). Directions refer to page movement. No API key, external model, or screenshots. Gesture completion alone does not prove that content moved; results report whether a scroll event was observed. A subsequent click still requires a uniquely resolved live element. The existing per-task deadline and protected-window checks remain in force.

## Reflex V4 / Android 0.8.0

Strict chains run up to eight explicit steps on-device. Each click/type needs a post-action `expect` label; optional `require_visible`, `skip_if_visible` and `abort_if_visible` enforce local screen-state decisions. An unknown guard fails closed. Stale nodes can be resolved again before dispatch; dispatched input is never automatically repeated. Scroll requires observed movement in strict chains. Accessibility events trigger local checks, with a bounded fallback when events are absent. Step timing and failure metadata are returned; no model/API or background execution. An expected label proves presence, not causation or completion of external transactions.

### 0.9.0 — Reflex V5

Snapshots and post-action inspections include `page_report`: bounded actionable refs, visible text, focus, scrollability, scan completeness and same-window label changes. The full tree remains compatible. Recovery resolves stale click refs locally by unique class/resource/semantic identity in the same window. Chrome's unnamed clickable wrappers can use one visible named child. Native clicks are preferred; a rejected or unsupported standalone native click may use one fresh, uniquely identified, unobstructed coordinate gesture after checking for UI changes, never after an accepted input. Strict chains can select coordinates before dispatch when native click is unsupported. Ambiguity, protected focus, incomplete scans and changed windows stop recovery. Failed actions return a safe fresh inspection when possible. Strict chains retain postcondition verification and never repeat accepted inputs. Page summaries are observations, not proof of unseen content or external transactions.

### 0.10.0 — Reflex V6 browser missions

`android_browse` opens 1–3 explicitly supplied HTTPS URLs in Chrome with an Android VIEW intent, removing omnibox input and suggestion races. The on-device reader verifies the visible URL, reads only the visible web accessibility subtree, optionally checks expected visible text, and collects a bounded number of scroll viewports (up to 4 scrolls total). It returns deduplicated visible text, observed link labels, verification state, scan limits, per-page time and partial results on failure. No LLM, extra model API, raw HTTP fetch, injected JavaScript, or automatic link-following. URLs must match exactly (redirects or elided addresses may fail verification). Chrome may open tabs. This is bounded visible-page reading, not a full crawler. Existing 8.5-second device / 10-second server deadlines remain in force.

### 0.11.0 — Reflex V7 Live UI

Task-scoped opt-in live controls, separate IDs from standard snapshot refs. Bounded accessibility scan while idle, event-triggered refresh, acknowledged deltas over the existing authenticated connection. No editable field values, no screenshots, no history. Sensitive focus or other foreground apps invalidate the frame. Live click checks current revision, window, target signature and authorization before a single native action. Stop, disconnect and expiry clear the session.

### 0.12.0 — Reflex V8 UI Atlas
Opt-in learning via `android_live_start(...,learn=true)`. Bounded structural tree (paths, roles, hashed resource identifiers, fixed generic control labels, state flags), in-memory local cache and observed transitions after accepted live clicks. No background cross-app surveillance, notification contents, typed text, screenshots or raw screen text history. Live click may recover a unique semantic identity when geometry changes; current app/window and permission are mandatory. Selected and disabled controls now appear in live frames. Historical states are hints, not authority to execute.

### 0.13.0 — Reflex V9 adaptive scan and outcome learning
Chrome live scanning starts with a 180 ms budget, then expands bounded idle passes (up to 690 ms) and prioritizes WebView descendants. Partial flags remain explicit. V9 learning is automatic only inside an authorized live stream unless `learn=false`. Local generic-control score aggregates distinguish accepted, newly verified postconditions, already-present/uncertain postconditions, rejected native clicks and unverified outcomes. Optional live `expect`/`expect_selected` checks before and after the action. Reflex click results also supply outcome evidence while the same app is learning. No scores bypass live validation; no automatic clicking from fuzzy candidates. No arbitrary screen text, notification contents or typed values in long-lived learning memory.

### 0.14.0 — Reflex V10
Selected-state guards and newly observed postcondition evidence for bounded Reflex plans. No replay from historical selectors alone. Automatic skill training is limited to verified benign navigation controls on supported apps; typed search parameters are not retained.

### 0.14.1 stabilization
Focused-editor strict type selector (`@focused_editor`) resolves only the current enabled, visible, non-sensitive input focus. The same accessibility node must expose the exact requested value after dispatch. No automatic retry of dispatched inputs. Type values are not persisted in skills.

### 0.15.0 — local browser decision engine
Fast WebView reads automatically escalate to bounded deeper observation when necessary. Structured decision diagnostics distinguish hidden/mismatched URL, missing marker, unavailable web root and permission/deadline. An explicit public-page `allow_partial` flag with a caller-provided expected marker enables limited read-only observation when Chrome hides the URL; these results never count as URL-verified or successful full missions. No scroll or click on an unverified origin. No new model/API, no background behavior.

### 0.16.0 — Learning Lab
Local aggregate adaptive resolver policy by app and operation. Native text search and semantic accessibility tree are ranked by smoothed useful yield, measured latency and verified outcomes; bounded alternative read probes collect evidence. Focused-editor resolution is separately measured. Learning Lab is available from the home screen and displays real mission trends, source counts, ambiguity and uncertainty, with explicit enable and clear controls. No model/API, OCR, screen-text history, screenshots, typed values or URLs are stored by the metrics module. 24 apps, 40 recent successful samples per metric; samples are normalized by completed step/page and are not a controlled benchmark. Original guard and action authorization requirements remain unchanged.

### 0.16.1 — navigation polish
Home and Learning Lab are now two fixed bottom navigation tabs with vector-drawn icons and selected-state styling. Removed the large dashboard button and redundant Back button. The dashboard remains private and existing metrics/learning settings are unchanged. No server update is required.

### 0.17.0 — reviewed human teaching
Learning Lab includes a 60-second, opt-in clock-tab demonstration. Review and approve aggregate tab transitions locally before importing hints to the hub. Only supported Clock apps and four named tabs are observed. Remote actions stop teaching. No raw screen text, input or screenshots stored. See [architecture](../ARCHITECTURE.md).

### 0.18.0 — continuous structural memory
Replaces Teach a clock route with Learning Lab app approval, continuous foreground learning and independent sharing controls. Maps contain bounded native structural trees, state-local/context/global support and observed submenu edges; no raw labels, coordinates, web or conversation content. See [architecture](../ARCHITECTURE.md). Maps may be incomplete on custom UIs. Approved apps must be selected locally once.

### 0.18.1 — automatic memory and remembered authorization
Adaptive learning, filtered foreground structural learning and on-demand map sharing default to on. No app picker; sensitive/protected branches and ineligible apps remain excluded. Local switches can still be disabled and remain saved. App map capacity is 48 apps. An explicitly approved screen-control grant is remembered for the exact authenticated endpoint and device key; another pairing, local revocation or Accessibility revocation invalidates it. Existing 0.18.0 grants need one fresh confirmation. The UI adds lightweight motion/ripples and improves scheduling; live speed and coverage require device testing. No server update is required.

### 0.18.2 — generic navigation extraction
Package-independent fixed navigation descriptions and recognized tab/menu IDs, breadth-first bounded scans and partial advisory maps. Catalog reports safe-control coverage, including scans with no retained controls. Partial states are not executable. Sensitive/content filters and local revocation remain. Server 0.18.2 fixes package ID validation. New JVM policy tests run before APK compilation.

### 0.18.3 — submenu learning
Bounded descendant-label extraction, structural menu/tab groups with parent/child links, fixed-label menu subset recognition and tree display in Learning Lab. Inferred controls are advisory only. Existing content exclusions, explicit replay boundaries and local controls are preserved.
